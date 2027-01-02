// spec/app/voice/dictation.md, "Story: Dictate instead of typing"; spec/app/voice/dictation.md, "Stopping keeps the clip and transcribes it"; spec/app/voice/dictation.md, "Closing the recorder abandons what it was doing, and a late answer to it is refused"; spec/app/voice/route.md, "Story: Choose where speech is processed"
package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.ipc.AlphaVoiceContinuation;
import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaCloudSpeechPlugin;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.AlphaLocalSpeechPlugin;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaControlPolicy;
import ai.alphacompute.control.AlphaUiControlExecutor;
import ai.alphacompute.ipc.AlphaCameraCaptureHandoff;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.IAlphaActionCallback;
import ai.alphacompute.ipc.IAlphaBrowserPageReply;
import ai.alphacompute.ipc.IAlphaBrowserPageSource;
import ai.alphacompute.ipc.IAlphaContextRegistry;
import ai.alphacompute.ipc.IAlphaFilesActionSource;
import ai.alphacompute.ipc.SuiteScreenObservation;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import android.app.Application;
import android.app.DirectAction;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.graphics.Rect;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.WindowManager;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import org.json.JSONException;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowKeyguardManager;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSettings;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/**
 * Verifies native floating overlay voice capture, collapse cancellation, recordingId resolution,
 * and local TTS length capping in {@link AlphaOverlayChatClient}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaOverlayChatClientVoiceTest {
    private Application app;

    private record AskedLease(AlphaOverlayChatClient.LeaseConsent consent, String appLabel) {}

    private static final class RecordingListener implements AlphaOverlayChatClient.Listener {
        final List<Boolean> listeningStates = new ArrayList<>();
        final List<Boolean> playbackStates = new ArrayList<>();
        final List<String> statusTexts = new ArrayList<>();
        final List<String> transcripts = new ArrayList<>();
        final List<String> drafts = new ArrayList<>();
        final List<String> partials = new ArrayList<>();
        final List<Float> levels = new ArrayList<>();
        @Override public void onVoicePartialTranscript(String words) { partials.add(words); }
        @Override public void onVoiceLevelChanged(float level) { levels.add(level); }
        @Override public void onVoiceDraft(String transcript) { drafts.add(transcript); }

        final List<String> assistantUpdates = new ArrayList<>();
        final List<String> progressLabels = new ArrayList<>();
        final List<List<AlphaOverlayChatClient.StepSummary>> progressSteps = new ArrayList<>();
        final List<String> assistantReplies = new ArrayList<>();
        final List<String> assistantErrors = new ArrayList<>();
        final List<AskedLease> leaseRequests = new CopyOnWriteArrayList<>();
        final List<String> reviewTitles = new CopyOnWriteArrayList<>();
        final AtomicReference<Boolean> nextProposalDecision = new AtomicReference<>(null);
        final List<AlphaOverlayChatClient.ControlStopOutcome> controlStops = new CopyOnWriteArrayList<>();
        final List<Boolean> controlStates = new CopyOnWriteArrayList<>();
        final CountDownLatch assistantSettled = new CountDownLatch(1);
        final CountDownLatch controlStopSettled = new CountDownLatch(1);
        final CountDownLatch controlStateRead = new CountDownLatch(1);
        final CountDownLatch controlInactive = new CountDownLatch(1);
        @Override public void onAssistantDelta(String accumulatedText) { assistantUpdates.add(accumulatedText); }
        @Override public void onAssistantProgress(String label, List<AlphaOverlayChatClient.StepSummary> steps) {
            progressLabels.add(label);
            progressSteps.add(steps);
        }
        @Override public void onAssistantDone(String finalText, boolean spoken) {
            assistantReplies.add(finalText);
            assistantSettled.countDown();
        }
        @Override public void onAssistantError(String message) {
            assistantErrors.add(message);
            assistantSettled.countDown();
        }
        int spokenInterruptions;
        @Override public void onSpokenTurnInterrupted() { spokenInterruptions++; }
        Runnable onListening = () -> {};
        @Override public void onVoiceState(boolean listening, String statusText) {
            listeningStates.add(listening);
            statusTexts.add(statusText);
            if (listening) onListening.run();
        }
        @Override public void onVoicePlaybackState(boolean speaking) {
            playbackStates.add(speaking);
        }
        @Override public void onLeaseRequested(AlphaOverlayChatClient.LeaseConsent consent, String appLabel) {
            leaseRequests.add(new AskedLease(consent, appLabel));
        }
        @Override public void onProposalReview(
            String title,
            String detail,
            String approveLabel,
            String cancelLabel,
            java.util.function.Consumer<Boolean> choose
        ) {
            reviewTitles.add(title);
            choose.accept(nextProposalDecision.get());
        }
        @Override public void onControlStop(AlphaOverlayChatClient.ControlStopOutcome outcome) {
            controlStops.add(outcome);
            controlStopSettled.countDown();
        }
        @Override public void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps) {
            controlStates.add(active);
            if (!active) controlInactive.countDown();
            controlStateRead.countDown();
        }
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_VOICE_MODE, "cloud");
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_AI_MODE, "cloud");
    }

    @After
    public void tearDown() {
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_VOICE_MODE, "cloud");
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_AI_MODE, "cloud");
    }

    @Test
    public void displaysProgressWithoutAddingItToTheStreamedReply() throws Exception {
        RecordingListener listener = new RecordingListener();
        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener)) {
            AlphaOverlayChatClient.StreamedReply reply = new AlphaOverlayChatClient.StreamedReply("Open Maps");
            JSONObject cue = new JSONObject().put("type", "acknowledgment").put("text", "Sure.");
            client.consumeEventObject(cue, reply, null, false);
            client.consumeEventObject(cue, reply, null, false);
            JSONObject parallel = steps("running", "running");
            client.consumeEventObject(parallel, reply, null, false);
            client.consumeEventObject(steps("done", "running"), reply, null, false);
            JSONObject failed = steps("done", "not_done", "running");
            client.consumeEventObject(failed, reply, null, false);
            client.consumeEventObject(failed, reply, null, false);
            client.consumeEventObject(steps("done", "not_done", "proposed", "running"), reply, null, false);
            client.consumeEventObject(steps("done", "not_done", "proposed", "proposed", "running"), reply, null, false);
            client.consumeEventObject(steps("done", "not_done", "proposed", "proposed", "done", "running"), reply, null, false);
            client.consumeEventObject(new JSONObject().put("type", "token").put("text", "draft").put("provisional", true), reply, null, false);
            assertEquals("", reply.words.toString());
            assertTrue(listener.assistantUpdates.isEmpty());
            client.consumeEventObject(new JSONObject().put("type", "token").put("text", "Ready."), reply, null, false);
            assertEquals("Ready.", reply.words.toString());
            client.consumeEventObject(new JSONObject().put("type", "done").put("fullText", ""), reply, null, false);
            client.consumeEventObject(steps("done", "done", "done", "done", "done", "done", "running"), reply, null, false);
            AlphaOverlayChatClient.StreamedReply quiet = new AlphaOverlayChatClient.StreamedReply("Check Maps without commentary");
            client.consumeEventObject(cue, quiet, null, false);
            client.consumeEventObject(failed, quiet, null, false);
            assertEquals(List.of("Ready.", ""), listener.assistantUpdates);
            assertEquals(
                List.of("Sure.", "Using Notes", "Using Notes", "Using Maps", "Using Notes", "Using Notes", "Using Notes"),
                listener.progressLabels
            );
            assertEquals(7, listener.progressSteps.size());
            assertTrue(listener.progressSteps.get(0).isEmpty());
            assertEquals(
                List.of(
                    new AlphaOverlayChatClient.StepSummary("Using Notes", "done"),
                    new AlphaOverlayChatClient.StepSummary("Using Notes", "not_done"),
                    new AlphaOverlayChatClient.StepSummary("Using Maps", "running")
                ),
                listener.progressSteps.get(3)
            );
            assertEquals("", reply.words.toString());
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void osSettingsCanDescribeTheWholeHubAndNavigateBackFromLocalAiAndLinuxTerminal() {
        var settings = new ComponentName("ai.alphacompute.os.settings", "ai.alphacompute.os.settings.AlphaSettingsHubActivity");
        var initialHubControls = List.of(
            settingsAction("settings-os-hub", "Local AI"),
            settingsAction("settings-os-hub", "Phone Use"),
            settingsAction("settings-os-hub", "Notification summaries"),
            settingsAction("settings-os-hub", "Sandboxed Google Play"),
            settingsAction("settings-os-hub", "Themes & navigation"),
            settingsAction("settings-os-hub", "Linux Terminal (AVF)")
        );
        var hub = AlphaNativeScreen.Offer.parse(settings, initialHubControls, 1);
        assertNotNull(hub);
        assertEquals("Alpha OS", hub.text());
        assertEquals(6, hub.actions().size());
        var resident = settingsAction("settings-os-hub", "Resident Agent");
        resident.getExtras().putString("text", "Private runtime status fixture");
        assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(resident), 1));
        resident.getExtras().remove("text");
        var hubControls = new ArrayList<>(initialHubControls);
        hubControls.add(0, resident);
        var privatePages = java.util.Map.of(
            "settings-os-account", "Account",
            "settings-os-passwords", "Passwords & autofill",
            "settings-os-updates", "System updates",
            "settings-os-provider-keys", "AI engine & API keys",
            "settings-os-device-privacy", "Device & privacy"
        );
        for (var entry : privatePages.entrySet()) {
            hubControls.add(settingsAction("settings-os-hub", entry.getValue()));
            String layer = entry.getKey();
            var page = AlphaNativeScreen.Offer.parse(settings, List.of(settingsAction(layer, "Back")), 2);
            assertNotNull(layer, page);
            assertEquals(entry.getValue(), page.text());
            assertEquals(1, page.actions().size());
            assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(settingsAction(layer, "Reveal")), 2));
            var privateBack = settingsAction(layer, "Back");
            privateBack.getExtras().putString("text", "Private field");
            assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(privateBack), 2));
        }
        assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(settingsAction("settings-os-hub", "Phone Use & APK Control")), 1));
        var residentHub = AlphaNativeScreen.Offer.parse(settings, hubControls, 1);
        assertNotNull(residentHub);
        assertEquals(12, residentHub.actions().size());
        assertTrue(residentHub.summary().contains("Resident Agent, Local AI"));
        assertFalse(residentHub.summary().contains("Private runtime status fixture"));
        assertNull(AlphaNativeScreen.Offer.parse(new ComponentName(settings.getPackageName(), "OtherActivity"), List.of(resident), 1));
        assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(nativeAction("settings", "settings-os-hub", "field", "Resident Agent")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(settingsAction("settings-os-local-ai", "Resident Agent")), 1));

        String updates = "settings-os-updates";
        var updateBack = settingsAction(updates, "Back");
        var updateRefresh = settingsAction(updates, "Refresh update status");
        var updatePage = AlphaNativeScreen.Offer.parse(settings, List.of(updateBack, updateRefresh), 2);
        assertNotNull(updatePage);
        assertEquals("System updates\n\nVisible controls include Back, Refresh update status.", updatePage.summary());
        for (var invalid : List.of("Check for updates", "Install", "Restart now", "Refresh status")) {
            assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(updateBack, settingsAction(updates, invalid)), 2));
        }
        assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(settingsAction("settings-os-account", "Refresh update status")), 2));
        updateRefresh.getExtras().putString("version", "Private build");
        assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(updateBack, updateRefresh), 2));

        var back = settingsAction("settings-os-local-ai", "Back");
        var refresh = settingsAction("settings-os-local-ai", "Refresh local AI status");
        var localAi = AlphaNativeScreen.Offer.parse(settings, List.of(back, refresh), 2);
        assertNotNull(localAi);
        assertEquals("Local AI", localAi.text());
        assertEquals(2, localAi.actions().size());
        assertNull(AlphaNativeScreen.Offer.parse(settings,
            List.of(back, settingsAction("settings-os-local-ai", "Delete model")), 2));

        var metered = "settings-os-local-ai-cellular-confirmation";
        var cancel = settingsAction(metered, "Cancel");
        cancel.getExtras().putString("text", "Private model fixture");
        assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(cancel), 1));
        cancel.getExtras().remove("text");
        var confirmation = AlphaNativeScreen.Offer.parse(settings, List.of(cancel), 3);
        assertNotNull(confirmation);
        assertEquals("Cellular download confirmation", confirmation.text());
        assertEquals("Cellular download confirmation\n\nVisible controls include Cancel.", confirmation.summary());
        assertEquals(1, confirmation.actions().size());
        assertNull(AlphaNativeScreen.Offer.parse(new ComponentName(settings.getPackageName(), "OtherActivity"), List.of(cancel), 3));
        assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(back, cancel), 3));
        assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(cancel, settingsAction(metered, "Use cellular")), 3));
        assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(nativeAction("settings", metered, "field", "Cancel")), 3));

        var terminalBack = settingsAction("settings-os-linux-terminal", "Back");
        var terminalRefresh = settingsAction("settings-os-linux-terminal", "Refresh status");
        terminalRefresh.getExtras().putString("text", "Private endpoint and bearer fixture");
        assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(terminalRefresh), 1));
        terminalRefresh.getExtras().remove("text");
        var terminal = AlphaNativeScreen.Offer.parse(settings, List.of(terminalBack, terminalRefresh), 3);
        assertNotNull(terminal);
        assertEquals("Linux Terminal\n\nVisible controls include Back, Refresh status.", terminal.summary());
        assertEquals(2, terminal.actions().size());
        assertNull(AlphaNativeScreen.Offer.parse(new ComponentName(settings.getPackageName(), "OtherActivity"), List.of(terminalRefresh), 3));
        assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(settingsAction("settings-os-local-ai", "Refresh status")), 3));
        assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(nativeAction("settings", "settings-os-linux-terminal", "field", "Refresh status")), 3));
        for (String withheld : List.of("Copy setup", "Launch Linux Terminal", "Enable loopback CLI bridge", "Rotate token")) {
            assertNull(AlphaNativeScreen.Offer.parse(settings, List.of(terminalBack, settingsAction("settings-os-linux-terminal", withheld)), 3));
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void browserControlsAcceptOnlyTheSignedActivityProtocolAndFixedVisibleLabels() {
        var app = AlphaNativeScreen.BROWSER_ACTIVITY;
        assertTrue(AlphaNativeScreen.isOwnedScreenPackage(app.getPackageName()));
        var menu = nativeAction("browser", "browser-page", "button", "Menu");
        var other = nativeAction("browser", "browser-page", "button", "Bookmark page");
        var page = AlphaNativeScreen.Offer.parse(app, List.of(menu, other), 1);
        assertNotNull(page);
        assertEquals(1, page.actions().size());
        assertTrue(page.summary().contains("Menu"));
        assertFalse(page.summary().contains("Bookmark"));
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(other), 1));
        assertNull(AlphaNativeScreen.Offer.parse(new ComponentName(app.getPackageName(), "OtherActivity"), List.of(menu), 2));
        var library = nativeAction("browser", "browser-menu", "button", "Library");
        var history = nativeAction("browser", "browser-library", "button", "History");
        assertNotNull(AlphaNativeScreen.Offer.parse(app, List.of(library), 3));
        assertNotNull(AlphaNativeScreen.Offer.parse(app, List.of(history), 3));
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(menu, history), 3));
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(history, history), 3));
        for (String label : List.of("Open saved page", "Clear history", "Private tab", "Delete", "Ask")) {
            var unsafe = nativeAction("browser", "browser-library", "button", label);
            assertNull(AlphaNativeScreen.Offer.parse(app, List.of(unsafe), 4));
        }
        var field = nativeAction("browser", "browser-find", "field", "Find in page");
        var close = nativeAction("browser", "browser-find", "button", "Close find in page");
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(field), 5));
        assertNotNull(AlphaNativeScreen.Offer.parse(app, List.of(field, close), 5));
        field.getExtras().putString("query", "Hidden search");
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(field, close), 6));
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(nativeAction("browser", "private-tab", "button", "Menu")), 7));
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(nativeAction("browser", "browser-menu", "field", "Library")), 8));
    }

    @Test
    public void browserRetryRequiresTheFullLibraryAndNeverReachesPageReloadOrRecovery() {
        var app = AlphaNativeScreen.BROWSER_ACTIVITY;
        var retry = nativeAction("browser", "browser-library", "button", "Retry");
        var history = nativeAction("browser", "browser-library", "button", "History");
        var bookmarks = nativeAction("browser", "browser-library", "button", "Bookmarks");
        var back = nativeAction("browser", "browser-library", "button", "Back to page");
        var command = AlphaNativeScreen.BrowserCommand.parse(AlphaOverlayChatClient.namedPhoneUse("Press Retry"));
        assertNotNull(command);
        assertTrue(command.availableOn("browser-library"));
        assertFalse(command.availableOn("browser-page"));
        assertNotNull(AlphaNativeScreen.Offer.parse(app, List.of(retry, history, bookmarks, back), 1));
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(retry), 1));
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(retry, history, bookmarks), 1));
        for (String layer : List.of("browser-page", "browser-menu", "browser-find")) {
            assertNull(AlphaNativeScreen.Offer.parse(app, List.of(nativeAction("browser", layer, "button", "Retry")), 1));
        }
        for (String label : List.of("Replace bookmarks", "Review replacement", "Clear history")) {
            assertNull(AlphaNativeScreen.BrowserCommand.parse(AlphaOverlayChatClient.namedPhoneUse("Press " + label)));
            assertNull(AlphaNativeScreen.Offer.parse(app,
                List.of(history, bookmarks, back, nativeAction("browser", "browser-library", "button", label)), 2));
        }
    }

    @Test
    public void browserRequiresAnExplicitNamedPressOrFillAndKeepsTheQueryOutOfTheReply() {
        for (String label : List.of("Menu", "Close menu", "Library", "History", "Bookmarks", "Back to page",
            "Find in page", "Close find in page", "New tab", "Next match", "Previous match")) {
            var command = AlphaNativeScreen.BrowserCommand.parse(AlphaOverlayChatClient.namedPhoneUse("Press " + label));
            assertNotNull(label, command);
            assertNull(command.value());
        }
        var fill = AlphaNativeScreen.BrowserCommand.parse(
            AlphaOverlayChatClient.namedPhoneUse("Fill Find in page with Exact  words"));
        assertNotNull(fill);
        assertEquals("Exact  words", fill.value());
        assertTrue(fill.availableOn("browser-find"));
        assertFalse(fill.availableOn("browser-menu"));
        assertEquals("Fill Find in page", fill.summary());
        var find = AlphaNativeScreen.BrowserCommand.parse(
            AlphaOverlayChatClient.namedPhoneUse("Tap the Find in page button."));
        assertNotNull(find);
        assertTrue(find.availableOn("browser-menu"));
        assertFalse(find.availableOn("browser-find"));
        assertEquals("Press Find in page", find.summary());
        var address = AlphaNativeScreen.BrowserCommand.parse(
            AlphaOverlayChatClient.namedPhoneUse("Please fill the Address with tea  with roses."));
        assertNotNull(address);
        assertEquals("tea  with roses.", address.value());
        assertTrue(address.availableOn("browser-address"));
        assertFalse(address.availableOn("browser-home"));
        assertEquals("Fill Address", address.summary());
        assertEquals(address, AlphaNativeScreen.BrowserCommand.parse(
            AlphaOverlayChatClient.namedPhoneUse("Please fill the Address field with tea  with roses.")));
        assertEquals(fill, AlphaNativeScreen.BrowserCommand.parse(
            AlphaOverlayChatClient.namedPhoneUse("Fill Find in page FIELD with Exact  words")));
        for (String prefix : List.of("my", "THIS")) {
            assertEquals(address, AlphaNativeScreen.BrowserCommand.parse(
                AlphaOverlayChatClient.namedPhoneUse("Please fill " + prefix + " Address with tea  with roses.")));
            assertEquals(fill, AlphaNativeScreen.BrowserCommand.parse(
                AlphaOverlayChatClient.namedPhoneUse("Fill " + prefix + " Find in page with Exact  words")));
        }
        var search = AlphaNativeScreen.BrowserCommand.parse(
            AlphaOverlayChatClient.namedPhoneUse("Fill my Search Google or type a URL with tea"));
        assertNotNull(search);
        assertTrue(search.availableOn("browser-home"));
        assertFalse(search.availableOn("browser-address"));
        assertEquals(search, AlphaNativeScreen.BrowserCommand.parse(
            AlphaOverlayChatClient.namedPhoneUse("Fill my Search Google or type a URL field with tea")));
        for (String request : List.of("Can you fill this Address with tea  with roses.",
            "Could you please fill the Address field with tea  with roses.",
            "Would you type tea  with roses. into my Address field?",
            "Please,type tea  with roses. into the Address field?",
            "Can you please, enter tea  with roses. in Address field?",
            "Would you type tea  with roses. into my Address field", "Please enter tea  with roses. in Address")) {
            assertNull(AlphaOverlayChatClient.namedPhoneUse(request));
            assertEquals(address, AlphaNativeScreen.BrowserCommand.parse(AlphaNativeScreen.BrowserCommand.localRequest(request)));
        }
        for (String request : List.of("Enter Exact  words in Find in page", "Could you please type Exact  words into the Find in page field",
            "Enter Exact  words in Find in page field.")) {
            assertEquals(fill, AlphaNativeScreen.BrowserCommand.parse(AlphaNativeScreen.BrowserCommand.localRequest(request)));
        }
        assertEquals(search, AlphaNativeScreen.BrowserCommand.parse(
            AlphaNativeScreen.BrowserCommand.localRequest("Type tea into this Search Google or type a URL")));
        String longest = "a".repeat(4_000);
        var bounded = AlphaNativeScreen.BrowserCommand.parse(AlphaNativeScreen.BrowserCommand.localRequest("Type " + longest + " in Address"));
        assertNotNull(bounded);
        assertEquals(longest, bounded.value());
        for (String request : List.of("Type " + longest + "x into Address", "Type private into Address and press Go",
            "Type private into Address field? and press Go", "Type private into Address field? in Find in page field.",
            "Type private into Address?",
            "Type private into Address in Find in page", "Enter words in London into Address", "Type private into Address field field",
            "Type private  into Address", "Type  private into Address", "Enter private into the\tAddress",
            "Type \u00a0private into Address", "Enter private\u2028words in Find in page",
            "Would you enter private\ntext in my Find in page", "Type \"private\" into Address", "Enter into Address")) {
            assertNull(AlphaNativeScreen.BrowserCommand.parse(AlphaNativeScreen.BrowserCommand.localRequest(request)));
            assertTrue(AlphaNativeScreen.BrowserCommand.targetsDraft(request));
        }
        for (String request : List.of("Please type something into Library", "Can you enter text into Addressbook",
            "Would you press the Menu button", "Could you fill my Address without a prompt")) {
            assertNull(AlphaNativeScreen.BrowserCommand.localRequest(request));
            assertFalse(AlphaNativeScreen.BrowserCommand.targetsDraft(request));
        }
        for (String request : List.of("Please fill my Address with: draft", "Fill THIS Find in page with key\nwords",
            "Fill this Address field with", "Fill my Find in page field with  private",
            "Fill my\tSearch Google or type a URL with words", "Fill this Address with")) {
            assertNull(AlphaNativeScreen.BrowserCommand.parse(AlphaOverlayChatClient.namedPhoneUse(request)));
            assertTrue(AlphaNativeScreen.BrowserCommand.targetsDraft(request));
        }
        assertFalse(AlphaNativeScreen.BrowserCommand.targetsDraft("Fill my Address without a prompt"));
        assertFalse(AlphaNativeScreen.BrowserCommand.targetsDraft("Fill my Address field without a prompt"));
        assertFalse(AlphaNativeScreen.BrowserCommand.targetsDraft("Fill this Library with words"));
        for (String request : List.of("Tell me about Menu", "Find in page", "Press Delete", "Click History and open the first one",
            "Fill Library with title", "Press Ask Alpha", "Press Reload", "Press Clear history",
            "Fill my Library with words", "Fill this my Address with tea", "Press this Find in page",
            "Fill Address field field with tea", "Fill the Library field with tea", "Press Find in page field",
            "Tap the Address button.", "Fill the Library with title", "Tap the Edit address tab.")) {
            assertNull(request, AlphaNativeScreen.BrowserCommand.parse(AlphaOverlayChatClient.namedPhoneUse(request)));
        }
    }

    @Test
    public void aospHomeOffersOnlyItsMountedMenuButtonOrDrawerSearch() {
        var launcher = new ComponentName("com.android.launcher3", "com.android.launcher3.uioverrides.QuickstepLauncher");
        var appsList = nativeAction("launcher", "launcher-home-menu", "button", "Apps list");
        var searchApps = nativeAction("launcher", "launcher-apps", "field", "Search apps");
        var menu = AlphaNativeScreen.Offer.parse(launcher, List.of(appsList), 1);
        assertNotNull(menu);
        assertEquals("launcher-home-menu", menu.layer());
        assertEquals("Home menu", menu.text());
        assertEquals(1, menu.actions().size());
        var drawer = AlphaNativeScreen.Offer.parse(launcher, List.of(searchApps), 2);
        assertNotNull(drawer);
        assertEquals("launcher-apps", drawer.layer());
        assertEquals("Apps list", drawer.text());
        assertEquals(1, drawer.actions().size());
        assertNull(AlphaNativeScreen.Offer.parse(launcher, List.of(appsList, searchApps), 3));
        assertNull(AlphaNativeScreen.Offer.parse(launcher,
            List.of(nativeAction("launcher", "launcher-apps", "button", "Uninstall")), 4));
        assertNull(AlphaNativeScreen.Offer.parse(launcher,
            List.of(nativeAction("launcher", "launcher-home-menu", "field", "Search apps")), 5));
        var widgetPicker = new ComponentName("com.android.launcher3", "com.android.launcher3.QuickstepWidgetPickerActivity");
        assertNull(AlphaNativeScreen.Offer.parse(widgetPicker, List.of(appsList), 6));
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void onlyTheImageSignedSelectedQuickstepHomeCanOfferLauncherActions() throws Exception {
        String packageName = "com.android.launcher3";
        String activityName = "com.android.launcher3.uioverrides.QuickstepLauncher";
        String apk = "/system_ext/priv-app/Launcher3QuickStep/Launcher3QuickStep.apk";
        var launcher = new ComponentName(packageName, activityName);
        var picker = new ComponentName(packageName, "com.android.launcher3.QuickstepWidgetPickerActivity");
        var home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        var packages = Shadows.shadowOf(app.getPackageManager());
        var screen = new AlphaNativeScreen(null, app, null, arrival -> {});
        var signer = releaseCertificate("releasekey");
        var wrongSigner = releaseCertificate("alphaphone_app");
        var expected = launcherPackage(launcher, apk, List.of(signer));

        packages.installPackage(expected);
        var resolved = new ResolveInfo();
        resolved.isDefault = true;
        resolved.activityInfo = expected.activities[0];
        packages.setResolveInfosForIntent(home, List.of(resolved));
        assertTrue(screen.isSelectedAospHome(launcher));
        assertTrue(ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.isAvailabilitySurface(app, packageName, activityName));
        assertFalse(ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.isAvailabilitySurface(app, packageName, picker.getClassName()));
        assertFalse(ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.isAvailabilitySurface(app, "other.launcher", activityName));
        assertTrue(screen.isSignedOwnedActivity(launcher));
        assertFalse(screen.isSelectedAospHome(picker));
        assertFalse(screen.isSignedOwnedActivity(picker));

        packages.setResolveInfosForIntent(home, List.of());
        assertFalse(screen.isSelectedAospHome(launcher));
        assertFalse(ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.isAvailabilitySurface(app, packageName, activityName));
        assertFalse(screen.isSignedOwnedActivity(launcher));
        packages.setResolveInfosForIntent(home, List.of(resolved));

        packages.installPackage(launcherPackage(launcher, "/data/app/Launcher3QuickStep.apk", List.of(signer)));
        assertFalse(screen.isSignedOwnedActivity(launcher));
        packages.installPackage(launcherPackage(launcher, apk, List.of(wrongSigner)));
        assertTrue(screen.isSelectedAospHome(launcher));
        assertFalse(screen.isSignedOwnedActivity(launcher));
        packages.installPackage(launcherPackage(launcher, apk, List.of(signer, wrongSigner)));
        assertFalse(screen.isSignedOwnedActivity(launcher));
    }

    private static Signature releaseCertificate(String name) throws Exception {
        var file = Path.of("..", "..", "aosp", "signing", "public", name + ".x509.pem");
        try (var stream = Files.newInputStream(file)) {
            return new Signature(CertificateFactory.getInstance("X.509")
                .generateCertificate(stream).getEncoded());
        }
    }

    private static PackageInfo launcherPackage(ComponentName component, String apk, List<Signature> signers) {
        var installed = new PackageInfo();
        installed.packageName = component.getPackageName();
        installed.applicationInfo = new ApplicationInfo();
        installed.applicationInfo.packageName = installed.packageName;
        installed.applicationInfo.enabled = true;
        installed.applicationInfo.sourceDir = apk;
        installed.applicationInfo.flags = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_INSTALLED;
        installed.signingInfo = new SigningInfo();
        Shadows.shadowOf(installed.signingInfo).setSignatures(signers.toArray(Signature[]::new));
        var activity = new ActivityInfo();
        activity.packageName = installed.packageName;
        activity.name = component.getClassName();
        activity.applicationInfo = installed.applicationInfo;
        activity.enabled = true;
        activity.exported = true;
        installed.activities = new ActivityInfo[] {activity};
        return installed;
    }

    private static DirectAction settingsAction(String layer, String label) {
        return nativeAction("settings", layer, "button", label);
    }

    private static DirectAction nativeAction(String view, String layer, String role, String label) {
        var extras = new Bundle();
        extras.putString("protocol", "ai.alphacompute.screen.v1");
        extras.putString("view", view);
        extras.putString("layer", layer);
        extras.putLong("revision", 1);
        extras.putString("role", role);
        extras.putString("label", label);
        return new DirectAction.Builder(label).setExtras(extras).build();
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void aCoreScreenTurnDoesNotReopenItsDeadlineWhilePreparingAnAction() throws JSONException {
        var visible = new AtomicBoolean(true);
        var shown = new AtomicBoolean(false);
        var turn = new AlphaCoreScreenTurn("conversation", "room", "Fill Album name with a synthetic title",
            new AlphaNativeScreen.Description(new JSONObject(), "Photos", visible::get), () -> true, visible::get,
            ignored -> {}, (title, detail, callback) -> shown.set(true), () -> () -> {});
        ShadowSystemClock.advanceBy(Duration.ofMillis(127_600));
        assertTrue(turn.onScreen());
        visible.set(false);
        assertFalse(turn.onScreen());
        assertTrue(turn.current());
        visible.set(true);
        ShadowSystemClock.advanceBy(Duration.ofMillis(52_399));
        assertTrue(turn.onScreen());
        ShadowSystemClock.advanceBy(Duration.ofMillis(1));
        assertFalse(turn.current());
        assertFalse(turn.onScreen());
        assertNull(turn.yieldFocus());
        var approval = new ArrayList<Boolean>();
        turn.review("Fill Album name", "A synthetic title", null, approval::add);
        assertFalse(shown.get());
        assertEquals(java.util.Collections.singletonList(null), approval);
    }

    // spec/app/clock/alarms.md, "Story: Manage my alarms"
    @Test
    public void preparedClockDiscardShowsOnlyTheFixedOwnerReview() {
        var clock = new ComponentName("ai.alphacompute.clock", AlphaSuitePolicy.SUITE_ACTIVITY);
        String nonce = UUID.randomUUID().toString();
        String title = "Discard alarm changes?";
        String detail = "Close this editor and discard its unsaved changes. The saved alarm stays unchanged.";
        Bundle reply = new Bundle();
        reply.putString(SuiteScreenObservation.STATUS, "prepared");
        reply.putString(SuiteScreenObservation.REVIEW_NONCE, nonce);
        reply.putString(SuiteScreenObservation.REVIEW_TITLE, title);
        reply.putString(SuiteScreenObservation.REVIEW_DETAIL, detail);
        String editor = "clock-alarm-edit";
        assertEquals(new AlphaNativeScreen.ReviewPreview(nonce, title, detail), AlphaNativeScreen.ReviewPreview.parse(reply, clock, editor, "Cancel"));
        reply.putString(SuiteScreenObservation.REVIEW_DETAIL, detail + " Private alarm label");
        assertNull(AlphaNativeScreen.ReviewPreview.parse(reply, clock, editor, "Cancel"));
        reply.putString(SuiteScreenObservation.REVIEW_DETAIL, detail);
        reply.putString(SuiteScreenObservation.REVIEW_TITLE, "A different alarm action");
        assertNull(AlphaNativeScreen.ReviewPreview.parse(reply, clock, editor, "Cancel"));
        String saveTitle = "Save alarm changes?";
        String saveDetail = "Save this alarm's edited time. It will stay off.";
        reply.putString(SuiteScreenObservation.REVIEW_TITLE, saveTitle);
        reply.putString(SuiteScreenObservation.REVIEW_DETAIL, saveDetail);
        assertEquals(new AlphaNativeScreen.ReviewPreview(nonce, saveTitle, saveDetail),
            AlphaNativeScreen.ReviewPreview.parse(reply, clock, editor, "Save"));
        assertNull(AlphaNativeScreen.ReviewPreview.parse(reply, clock, editor, "Cancel"));
        reply.putString(SuiteScreenObservation.REVIEW_TITLE, title);
        reply.putString(SuiteScreenObservation.REVIEW_DETAIL, detail);
        assertNull(AlphaNativeScreen.ReviewPreview.parse(reply, clock, editor, "Save"));
        reply.putString(SuiteScreenObservation.REVIEW_TITLE, "Remove World Clock city");
        reply.putString(SuiteScreenObservation.REVIEW_DETAIL, "Remove Rome from World Clock.");
        assertNotNull(AlphaNativeScreen.ReviewPreview.parse(reply, clock, "clock-city-options", "Remove"));
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void aNoteDraftReviewIsOnlyForTheExactOfferedEditAndCanRunOnce() throws JSONException {
        var choose = new AtomicReference<Consumer<Boolean>>();
        var results = new ArrayList<Boolean>();
        var turn = new AlphaCoreScreenTurn("conversation", "room", "Fill the title",
            new AlphaNativeScreen.Description(new JSONObject(), "Notes", () -> true), () -> true, () -> true,
            ignored -> {}, (title, detail, callback) -> choose.set(callback), () -> () -> {});
        var request = new JSONObject().put("lease", UUID.randomUUID().toString()).put("role", "field")
            .put("label", "Title").put("value", "First draft");
        var previous = AlphaNativeScreen.Operation.parse(request);
        turn.review(previous.draftReviewTitle(), previous.draftReviewDetail("notes", "notes-editor"), previous, results::add);
        Consumer<Boolean> oldApproval = choose.get();
        var exact = AlphaNativeScreen.Operation.parse(request.put("value", "Current draft"));
        turn.review(exact.draftReviewTitle(), exact.draftReviewDetail("notes", "notes-editor"), exact, results::add);
        oldApproval.accept(true);
        assertFalse(turn.consumeActionReview(previous));
        assertFalse(turn.consumeActionReview(exact));
        choose.get().accept(true);
        assertFalse(turn.consumeActionReview(previous));
        var anotherLease = AlphaNativeScreen.Operation.parse(request.put("lease", UUID.randomUUID().toString()));
        assertFalse(turn.consumeActionReview(anotherLease));
        assertTrue(turn.consumeActionReview(exact));
        assertFalse(turn.consumeActionReview(exact));
        var done = AlphaNativeScreen.Operation.parse(new JSONObject().put("lease", UUID.randomUUID().toString())
            .put("role", "button").put("label", "Done"));
        var back = AlphaNativeScreen.Operation.parse(new JSONObject().put("lease", done.lease())
            .put("role", "button").put("label", "Back to notes"));
        assertEquals("Press “Done”", done.draftReviewTitle());
        assertEquals("Notes\n\nDone closes the editor and can save the current changes.", done.draftReviewDetail("notes", "notes-checklist-draft"));
        turn.review(done.draftReviewTitle(), done.draftReviewDetail("notes", "notes-checklist-draft"), done, results::add);
        assertFalse(turn.consumeActionReview(done));
        choose.get().accept(true);
        assertFalse(turn.consumeActionReview(back));
        assertTrue(turn.consumeActionReview(done));
        assertFalse(turn.consumeActionReview(done));
        var add = AlphaNativeScreen.Operation.parse(new JSONObject().put("lease", done.lease())
            .put("role", "button").put("label", "Add item"));
        var addPreview = new AlphaNativeScreen.ReviewPreview(UUID.randomUUID().toString(), "Add checklist item", "Checklist “Groceries”. Item “Local peaches”.");
        turn.prepared(addPreview);
        turn.review(addPreview.title(), addPreview.detail(), null, results::add);
        assertFalse(turn.consumeReview(addPreview.nonce()));
        choose.get().accept(true);
        assertFalse(turn.consumeActionReview(add));
        assertFalse(turn.consumeReview(UUID.randomUUID().toString()));
        assertTrue(turn.consumeReview(addPreview.nonce()));
        assertFalse(turn.consumeReview(addPreview.nonce()));
        var format = AlphaNativeScreen.Operation.parse(new JSONObject().put("lease", done.lease())
            .put("role", "button").put("label", "Turn into text"));
        String formatDetail = format.draftReviewDetail("notes", "notes-checklist-draft");
        assertEquals("Notes\n\nThis turns the checklist and pending item into text and can save the note automatically.", formatDetail);
        turn.review(format.draftReviewTitle(), formatDetail, format, results::add);
        assertFalse(turn.consumeActionReview(format));
        choose.get().accept(true);
        assertFalse(turn.consumeActionReview(add));
        assertTrue(turn.consumeActionReview(format));
        assertFalse(turn.consumeActionReview(format));
        var tick = AlphaNativeScreen.Operation.parse(new JSONObject().put("lease", done.lease())
            .put("role", "button").put("label", "Check item 2"));
        var untick = AlphaNativeScreen.Operation.parse(new JSONObject().put("lease", done.lease())
            .put("role", "button").put("label", "Uncheck item 2"));
        String tickDetail = tick.draftReviewDetail("notes", "notes-checklist-draft");
        assertEquals("Notes\n\nThis changes the item’s checkmark and can save the checklist automatically.", tickDetail);
        turn.review(tick.draftReviewTitle(), tickDetail, tick, results::add);
        assertFalse(turn.consumeActionReview(tick));
        choose.get().accept(true);
        assertFalse(turn.consumeActionReview(untick));
        assertTrue(turn.consumeActionReview(tick));
        assertFalse(turn.consumeActionReview(tick));
        assertEquals(java.util.Arrays.asList(null, true, true, true, true, true), results);
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void missingClockControlsExplainOnlyConfirmedAndroidConsentStates() {
        String unavailable = AlphaOverlayChatClient.missingOwnedScreenReply("Press New timer", true, true);
        assertEquals("I couldn’t see the active app screen. Reopen Ask Alpha and try again.", unavailable);
        var unseen = AlphaOverlayChatClient.ScreenIssue.UNSEEN;
        assertEquals(unavailable, unseen.reply(AlphaScreenContextActivity.Access.HIDDEN));
        assertEquals(unavailable, unseen.reply(AlphaScreenContextActivity.Access.GRANTED));
        var request = unseen.reply(AlphaScreenContextActivity.Access.REQUESTABLE);
        assertTrue(request.contains("hold Screen"));
        assertTrue(request.contains("Let Alpha read the screen"));
        assertFalse(request.contains("Take screenshot"));
        var blocked = unseen.reply(AlphaScreenContextActivity.Access.BLOCKED);
        assertTrue(blocked.contains("digital assistant settings"));
        assertFalse(blocked.contains("Let Alpha read the screen"));
        assertEquals("Turn on See screen to use the app’s controls.",
            AlphaOverlayChatClient.missingOwnedScreenReply("Press New timer", true, false));
    }

    @Test
    public void unavailableOwnedScreenAnswersTheCommandAndLeavesOtherTurnsToChat() {
        String fill = "Fill Title with After allowing access";
        assertNull(AlphaOverlayChatClient.missingOwnedScreenReply(fill, false, true));

        for (String prompt : List.of(fill, "Press Save", "tap back", "Click New note", "Press *", "Press #", "Press 10 min",
            "fill title with lowercase labels")) {
            assertEquals("I couldn’t see the active app screen. Reopen Ask Alpha and try again.",
                AlphaOverlayChatClient.missingOwnedScreenReply(prompt, true, true));
        }
        assertEquals("Turn on See screen to use the app’s controls.",
            AlphaOverlayChatClient.missingOwnedScreenReply(fill, true, false));
        for (String prompt : List.of("Fill me in with today’s news", "Press release ideas", "Tap into these ideas",
            "Explain how to fill Title with this text", "Fill Title with", "Fill Title with first\nsecond")) {
            assertNull(AlphaOverlayChatClient.missingOwnedScreenReply(prompt, true, true));
        }
        assertNull(AlphaOverlayChatClient.missingOwnedScreenReply("Tap Back", false, true));
        String unsupported = "Ask Alpha can’t use controls on this Launcher build.";
        assertEquals(unsupported, AlphaOverlayChatClient.unsupportedAospHomeReply("Press Apps list", true));
        assertEquals(unsupported, AlphaOverlayChatClient.unsupportedAospHomeReply("fill Search apps with Calendar", true));
        assertNull(AlphaOverlayChatClient.unsupportedAospHomeReply("Press Apps list", false));
        for (String prompt : List.of("Press Save", "Fill Search apps with", "Can you press Apps list?",
            "Press Apps list then call someone", "Fill Search apps with first\nsecond")) {
            assertNull(AlphaOverlayChatClient.unsupportedAospHomeReply(prompt, true));
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void describingTheScreenUsesOnlyCurrentEvidenceEvenWithoutAnAgent() throws Exception {
        var hidden = new AlphaOverlayChatClient.ScreenSnapshot(
            "ai.alphacompute.inbox", "Inbox", null, false, true, "", 0);
        var visible = new AlphaOverlayChatClient.ScreenSnapshot(
            "com.example.calendar", "Calendar", null, false, false, "Visible on screen: Today", 1);
        assertScreenReadReply("Describe the screen", hidden, true,
            "I couldn’t see the active app screen. Reopen Ask Alpha and try again.");
        assertScreenReadReply("Look at my screen", hidden, true,
            "I couldn’t see the active app screen. Reopen Ask Alpha and try again.");
        assertScreenReadReply("What do you see?", hidden, true,
            "I couldn’t see the active app screen. Reopen Ask Alpha and try again.");
        assertScreenReadReply("What controls are on this screen?", visible, false,
            "Turn on See screen to describe the active app screen.");
        assertScreenReadReply("Which fields can I fill?", visible, false,
            "Turn on See screen to describe the active app screen.");
        assertScreenReadReply("Which fields are visible?", visible, false,
            "Turn on See screen to describe the active app screen.");
        assertScreenReadReply("Which tab is selected?", visible, false,
            "Turn on See screen to describe the active app screen.");
        assertScreenReadReply("What tab is active here?", visible, true, "I can’t tell which tab is selected here.");
        String menu = "Which menu is open?";
        assertScreenReadReply(menu, visible, false, "Turn on See screen to describe the active app screen.");
        assertScreenReadReply(menu, visible, true, "I can’t tell which menu is open here.");
        assertScreenReadReply("List the visible fields", visible, false,
            "Turn on See screen to describe the active app screen.");
        String followUp = "Scroll down — what else is on this screen?";
        assertScreenReadReply(followUp, visible, false, "I haven’t scrolled. Turn on See screen to describe the active app screen.");
        assertScreenReadReply(followUp, hidden, true, "I haven’t scrolled. I couldn’t see the active app screen. Reopen Ask Alpha and try again.");

        assertScreenReadReply("Describe the screen", visible, true,
            "I couldn’t see the active app screen. Reopen Ask Alpha and try again.");

        var browser = new AlphaOverlayChatClient.ScreenSnapshot("ai.alphacompute.browser", "Browser", null, false, true, "", 0);
        for (String question : List.of("Describe the screen", "What else is on this screen?", followUp,
            "List the visible fields", "Please list visible buttons!", "List the visible controls",
            "Which fields are visible?", "Which fields can I fill?", "What buttons are available?", "Which panel is open and which fields are on it?")) {
            for (boolean currentOffer : new boolean[]{true, false}) {
                RecordingListener listener = new RecordingListener();
                try (var client = new AlphaOverlayChatClient(app, listener)) {
                    var screenAccess = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false,
                        turn -> { throw new AssertionError("A description cannot start a screen action"); }, () -> null);
                    client.sendPrompt(question, browser, true, false,
                        (current, reply) -> reply.accept(new AlphaNativeScreen.Description(new JSONObject(),
                            "Find in page is open in Browser.", () -> current.getAsBoolean() && currentOffer)),
                        screenAccess, () -> false, null);
                    assertTrue(listener.assistantSettled.await(5, TimeUnit.SECONDS));
                    String reply = currentOffer ? "Find in page is open in Browser."
                        : "I couldn’t see the active app screen. Reopen Ask Alpha and try again.";
                    assertEquals(List.of(question.equals(followUp) ? "I haven’t scrolled. " + reply : reply), listener.assistantReplies);
                    assertTrue(listener.assistantErrors.isEmpty());
                }
            }
        }

        String presets = "Name the available timer preset durations";
        assertEquals(AlphaIpcContract.ScreenRead.NONE, AlphaIpcContract.screenRead(presets + " and start a timer"));
        assertFalse(AlphaNativeScreen.BrowserCommand.readsControls(presets, false));
        assertNull(AlphaNativeScreen.AssistantCommand.parse(presets));
        var timers = clockOffer("""
            {"protocol":"ai.alphacompute.screen.v1","view":"clock","layer":"clock-timers","revision":3,"controls":[
                {"role":"tab","label":"Timers","value":"selected"},
                {"role":"tab","label":"Alarms","id":"b54c40df-7eb4-4cfe-ad11-6095294b63c3"},
                {"role":"option","label":"3m"},{"role":"option","label":"10m"},
                {"role":"button","label":"New timer","id":"21d7c33a-9d67-4247-9ec7-b3ec42cad453"}]}
            """);
        var city = clockOffer("""
            {"protocol":"ai.alphacompute.screen.v1","view":"clock","layer":"clock-add-city","revision":3,"controls":[
                {"role":"button","label":"Close add city","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                {"role":"field","label":"Search cities","id":"21d7c33a-9d67-4247-9ec7-b3ec42cad453"},
                {"role":"button","label":"Clear","id":"d1222868-ee84-4b79-8f3b-85504961a3b0"}]}
            """);
        var options = clockOffer("""
            {"protocol":"ai.alphacompute.screen.v1","view":"clock","layer":"clock-city-options","revision":3,"controls":[]}
            """);
        var optionsMetadata = AlphaNativeScreen.metadata(options, null, null, 0L);
        var nativeClock = new ComponentName("ai.alphacompute.native.clock", "ai.alphacompute.nativeapp.clock.ClockActivity");
        var alarmOptions = AlphaNativeScreen.Offer.parse(nativeClock,
            List.of(nativeAction("clock", "clock-alarm-options", "button", "Edit")), 1);
        var alarmMetadata = AlphaNativeScreen.metadata(alarmOptions, null, null, 0L);
        var cityMetadata = AlphaNativeScreen.metadata(city, null, null, 0L);
        var metadata = AlphaNativeScreen.metadata(timers, null, null, 0L);
        assertEquals("Timers", metadata.getJSONObject("screen").getString("tab"));
        assertTrue(timers.summary().contains("Timers (selected)"));
        var press = new JSONObject().put("lease", UUID.randomUUID().toString()).put("role", "button").put("label", "Timers");
        assertNull(timers.measured(AlphaNativeScreen.Operation.parse(press)));
        assertNotNull(timers.measured(AlphaNativeScreen.Operation.parse(press.put("label", "Alarms"))));
        var notes = new JSONObject().put("screen", new JSONObject().put("view", "notes"));
        var access = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false,
            turn -> { throw new AssertionError("A screen question cannot perform an action"); }, () -> null,
            () -> AlphaScreenContextActivity.Access.HIDDEN, "clock");
        String tab = "Which tab is selected?";
        assertEquals(AlphaIpcContract.ScreenRead.NONE, AlphaIpcContract.screenRead("Which menu is open and press Remove"));
        assertTrue(AlphaIpcContract.isScreenCommandChoice(menu));
        assertEquals(AlphaIpcContract.ScreenRead.NONE, AlphaIpcContract.screenRead("What tab is active and press Alarms"));
        String selected = "Clock has the “Timers” tab selected.";
        String durations = "Available timer presets include 3m, 10m.";
        String unavailable = "I couldn’t see the active app screen. Reopen Ask Alpha and try again.";
        String panel = "Which panel is open, and what is the exact label of its text field";
        String fields = "What screen is visible and what are the labels of its fields?";
        String cityAnswer = "Add city is open in Clock. Field “Search cities”.";
        assertEquals(AlphaIpcContract.ScreenRead.NONE, AlphaIpcContract.screenRead(panel + " and press Clear"));
        assertEquals(AlphaIpcContract.ScreenRead.NONE, AlphaIpcContract.screenRead(fields + " Fill Search cities with London"));
        record ClockRead(String prompt, AlphaNativeScreen.Offer offer, JSONObject metadata, boolean current, String answer) {}
        for (var read : List.of(new ClockRead(presets, timers, metadata, true, durations),
            new ClockRead("What timer presets are available?", timers, metadata, true, durations),
            new ClockRead(presets, timers, metadata, false, unavailable), new ClockRead(presets, timers, notes, true, unavailable),
            new ClockRead(tab, timers, metadata, true, selected), new ClockRead(tab, timers, metadata, false, unavailable),
            new ClockRead(tab, timers, notes, true, unavailable),
            new ClockRead("WHAT tab is currently active right now!", timers, metadata, true, selected),
            new ClockRead(menu, options, optionsMetadata, true, "City options is open."),
            new ClockRead(menu, options, optionsMetadata, false, unavailable),
            new ClockRead(menu, options, notes, true, unavailable),
            new ClockRead(menu, alarmOptions, alarmMetadata, true, "Alarm options is open."),
            new ClockRead(menu, alarmOptions, alarmMetadata, false, unavailable),
            new ClockRead(menu, alarmOptions, notes, true, unavailable),
            new ClockRead(menu, city, cityMetadata, true, AlphaNativeScreen.MENU_UNAVAILABLE),
            new ClockRead(panel + "?", city, cityMetadata, true, cityAnswer),
            new ClockRead(fields, city, cityMetadata, true, cityAnswer),
            new ClockRead(fields, city, cityMetadata, false, unavailable))) {
            var listener = new RecordingListener();
            try (var client = new AlphaOverlayChatClient(app, listener)) {
                client.setAiEngineConfiguredSupplierForTest(() -> false);
                client.sendPrompt(read.prompt(), null, true, false,
                    (current, reply) -> reply.accept(new AlphaNativeScreen.Description(read.metadata(),
                        read.offer().summary(AlphaIpcContract.screenRead(read.prompt()), "Clock"), () -> current.getAsBoolean() && read.current())),
                    access, () -> false, null);
                assertTrue(listener.assistantSettled.await(5, TimeUnit.SECONDS));
                assertEquals(List.of(read.answer()), listener.assistantReplies);
                assertTrue(listener.assistantErrors.isEmpty());
            }
        }

        for (var view : List.of("notes", "assistant")) {
            var other = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false,
                access.run(), () -> null, access.access(), view);
            var elsewhere = new RecordingListener();
            try (var client = new AlphaOverlayChatClient(app, elsewhere)) {
                client.setAiEngineConfiguredSupplierForTest(() -> false);
                client.sendPrompt(presets, null, true, false, (current, reply) -> reply.accept(view.equals("assistant")
                    ? null : new AlphaNativeScreen.Description(notes, "Notes", current)), other);
                assertTrue(elsewhere.assistantSettled.await(5, TimeUnit.SECONDS));
                assertEquals(List.of(AlphaOverlayChatClient.NO_AI_PROVIDER_ERROR), elsewhere.assistantErrors);
                assertTrue(elsewhere.assistantReplies.isEmpty());
            }
        }

        try (var client = new AlphaOverlayChatClient(app, new RecordingListener())) {
            var unobserved = new AlphaOverlayChatClient.ScreenSnapshot(
                "com.example.calendar", "Calendar", null, false, false, "App: Calendar", 0);
            assertNull(client.existingTurnPayload("What controls are on this screen?", unobserved, true, true));
            JSONObject grounded = client.existingTurnPayload("What controls are on this screen?", visible, true, true);
            assertTrue(grounded.getString("text").contains("Visible on screen: Today"));
            String ordinaryChat = "Describe the screen door in the story";
            assertEquals(ordinaryChat, client.existingTurnPayload(ordinaryChat, hidden, true, false).getString("text"));
        }
    }

    private static AlphaNativeScreen.Offer clockOffer(String wire) {
        var clock = new ComponentName("ai.alphacompute.clock", AlphaSuitePolicy.SUITE_ACTIVITY);
        var extras = new Bundle();
        extras.putString(SuiteScreenObservation.OFFER, wire);
        var host = new DirectAction.Builder(SuiteScreenObservation.APP_ACTION).setExtras(extras).build();
        var offer = AlphaNativeScreen.Offer.parse(clock, List.of(host), 3);
        assertNotNull(offer);
        return offer;
    }

    private void assertScreenReadReply(String prompt, AlphaOverlayChatClient.ScreenSnapshot screen, boolean seeScreen,
        String expected) throws Exception {
        RecordingListener listener = new RecordingListener();
        try (var client = new AlphaOverlayChatClient(app, listener)) {
            client.sendPrompt(prompt, screen, seeScreen, false, null, null, () -> false, null);
            assertTrue(listener.assistantSettled.await(5, TimeUnit.SECONDS));
            assertEquals(List.of(expected), listener.assistantReplies);
            assertTrue(listener.assistantErrors.isEmpty());
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void aStalledConversationStreamAbortsAndReportsOneFailure() throws Exception {
        stalledConversationStream("");
        stalledConversationStream("Part of the reply.");
    }

    private void stalledConversationStream(String partial) throws Exception {
        ChannelPolicy policy = new ChannelPolicy();
        assertTrue(policy.loadRouteTable(ChannelPolicy.CallerKind.RENDERER,
            "[{\"method\":\"POST\",\"path\":\"/api/conversations/fixture/messages/stream\",\"stream\":true}]"));
        CountDownLatch peerReading = new CountDownLatch(1);
        CountDownLatch peerClosed = new CountDownLatch(1);
        AgentSocketClient socket = new AgentSocketClient(path -> new AgentSocketClient.Link() {
            private final ByteArrayOutputStream request = new ByteArrayOutputStream();
            @Override public OutputStream output() { return request; }
            @Override public InputStream input() throws IOException {
                peerReading.countDown();
                InputStream held = new InputStream() {
                    @Override public int read() throws IOException {
                        try {
                            if (!peerClosed.await(5, TimeUnit.SECONDS)) throw new IOException("Stream was left open");
                            return -1;
                        } catch (InterruptedException stopped) {
                            Thread.currentThread().interrupt();
                            throw new IOException(stopped);
                        }
                    }
                };
                try {
                    String id = new JSONObject(request.toString(StandardCharsets.UTF_8)).getString("id");
                    String first = new JSONObject().put("id", id).put("stream", "response").put("status", 200) + "\n";
                    if (!partial.isEmpty()) {
                        String data = "data: " + new JSONObject().put("type", "delta").put("text", partial) + "\n\n";
                        first += new JSONObject().put("id", id).put("stream", "chunk")
                            .put("dataBase64", Base64.getEncoder().encodeToString(data.getBytes(StandardCharsets.UTF_8))) + "\n";
                    }
                    return new SequenceInputStream(new ByteArrayInputStream(first.getBytes(StandardCharsets.UTF_8)), held);
                } catch (JSONException invalid) {
                    throw new IOException(invalid);
                }
            }
            @Override public void close() { peerClosed.countDown(); }
        }, System::nanoTime);
        AgentChannel channel = new AgentChannel(policy, socket);
        assertTrue(channel.open(1, "fixture-token", Path.of("/tmp/fixture.sock")));
        RecordingListener listener = new RecordingListener();
        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener)) {
            byte[] request = "{\"text\":\"Hello\"}".getBytes(StandardCharsets.UTF_8);
            client.streamTurn(channel, "fixture", request, null, false, new AlphaOverlayChatClient.StreamedReply("Hello"), 1_000, () -> false);

            assertEquals(0, peerReading.getCount());
            assertEquals(0, peerClosed.getCount());
            assertTrue(policy.pending().isEmpty());
            assertTrue(policy.recent().stream().anyMatch(out -> out instanceof ChannelPolicy.Settled settled
                && settled.outcome().kind() == ChannelPolicy.OutcomeKind.ABORTED));
            assertEquals(partial.isEmpty() ? List.of() : List.of(partial), listener.assistantUpdates);
            String failure = "Alpha couldn’t confirm the result. Check the conversation before sending again.";
            assertEquals(List.of(partial.isEmpty() ? failure : partial + "\n\n" + failure), listener.assistantErrors);
            assertTrue(listener.assistantReplies.isEmpty());
        }
    }

    // spec/app/control/overlay.md, "The agent is told to stop only when the owner taps Stop, and asked for a lease only when the owner approves its asking"
    @Test
    public void phoneUseApprovalPostsOnlyTheCurrentResidentRequestWithTheFixedBounds() throws Exception {
        RecordingListener listener = new RecordingListener();
        AlphaOverlayChatClient.ScreenSnapshot captured = new AlphaOverlayChatClient.ScreenSnapshot(
            "com.example.captured", "Captured screen", null, false, false, "Captured controls", 1);
        String operation = "app_open_url";
        try (var peer = new PhoneUsePeer(captured.packageName); var client = new AlphaOverlayChatClient(app, listener)) {
            long firstAt = Math.max(1, System.currentTimeMillis() - 1_000);
            JSONObject first = phoneUseRequest(firstAt, operation);
            peer.liveRequest(first);
            peer.stream(client, captured, phoneUseFrame("done", false, first));
            assertEquals(1, listener.leaseRequests.size());
            AskedLease firstCard = listener.leaseRequests.get(0);
            assertEquals(new AlphaOverlayChatClient.LeaseRequest(PhoneUsePeer.TARGET, firstAt, operation), firstCard.consent().request());
            assertEquals(captured, firstCard.consent().source());
            assertEquals("Firefox", firstCard.appLabel());
            assertTrue(peer.leasePosts.isEmpty());
            assertEquals(AlphaOverlayChatClient.LeaseOutcome.REFUSED,
                client.approveControlLease(peer.channel, firstCard.consent(), () -> false));
            assertTrue(peer.leasePosts.isEmpty());

            long currentAt = firstAt + 1;
            JSONObject replacement = phoneUseRequest(currentAt, operation);
            peer.liveRequest(replacement);
            assertEquals(AlphaOverlayChatClient.LeaseOutcome.REFUSED,
                client.approveControlLease(peer.channel, firstCard.consent(), () -> true));
            assertTrue(peer.leasePosts.isEmpty());

            peer.stream(client, captured, phoneUseFrame("done", false, replacement));
            assertEquals(2, listener.leaseRequests.size());
            var current = listener.leaseRequests.get(1).consent();
            assertEquals(new AlphaOverlayChatClient.LeaseRequest(PhoneUsePeer.TARGET, currentAt, operation), current.request());
            assertTrue(peer.leasePosts.isEmpty());
            assertEquals(AlphaOverlayChatClient.LeaseOutcome.GRANTED,
                client.approveControlLease(peer.channel, current, () -> true));

            assertEquals(1, peer.leasePosts.size());
            JSONObject approval = peer.leasePosts.get(0);
            assertEquals(4, approval.length());
            assertEquals(PhoneUsePeer.TARGET, approval.getString("packageName"));
            assertTrue(approval.get("requestedAt") instanceof Number);
            assertEquals(currentAt, approval.getLong("requestedAt"));
            assertEquals(6, approval.get("maxOps"));
            assertEquals(60_000, approval.get("durationMs"));
            assertEquals(AlphaOverlayChatClient.LeaseOutcome.REFUSED,
                client.approveControlLease(peer.channel, current, () -> true));
            assertEquals(1, peer.leasePosts.size());
        }
    }

    // spec/app/control/overlay.md, "Native Phone Use limits approval to six steps for one minute"
    @Test
    public void phoneUseDoesNotConfirmAWiderLeaseThanTheOwnerReviewed() throws Exception {
        var captured = new AlphaOverlayChatClient.ScreenSnapshot("com.example.captured", "Captured screen", null,
            false, false, "Captured controls", 1);
        for (String mismatch : List.of("extraSteps", "extraTime", "expired", "spent", "otherDisplay", "otherApp", "missingId", "inactive")) {
            try (var peer = new PhoneUsePeer(captured.packageName); var client = new AlphaOverlayChatClient(app, new RecordingListener())) {
                long at = Math.max(1L, System.currentTimeMillis() - 1000L);
                peer.liveRequest(phoneUseRequest(at, "app_open_url"));
                switch (mismatch) {
                    case "extraSteps" -> peer.returnedSteps = 40;
                    case "extraTime" -> peer.returnedDurationMs = 300_000L;
                    case "expired" -> peer.returnedDurationMs = 0L;
                    case "spent" -> peer.leaseOverride = new JSONObject().put("usedOps", 1);
                    case "otherDisplay" -> peer.leaseOverride = new JSONObject().put("displayId", 1);
                    case "otherApp" -> peer.leaseOverride = new JSONObject().put("packageName", "com.example.other");
                    case "missingId" -> peer.leaseOverride = new JSONObject().put("leaseId", 0);
                    case "inactive" -> peer.leaseOverride = new JSONObject().put("status", "LeaseRevoked");
                }
                var request = new AlphaOverlayChatClient.LeaseRequest(PhoneUsePeer.TARGET, at, "app_open_url");
                var consent = new AlphaOverlayChatClient.LeaseConsent(request, peer.channel.policy().servingEpoch(), captured, () -> true, null);
                assertEquals(AlphaOverlayChatClient.LeaseOutcome.UNKNOWN, client.approveControlLease(peer.channel, consent, () -> true));
                assertEquals(1, peer.leasePosts.size());
                assertEquals(6, peer.leasePosts.get(0).getInt("maxOps"));
                assertEquals(60_000, peer.leasePosts.get(0).getInt("durationMs"));
            }
        }
    }

    // spec/app/control/overlay.md, "Story: Approve and stop Alpha in another app"
    @Test
    public void phoneUseConsentRequiresAnExactCurrentRequestInTheTerminalActionResult() throws Exception {
        RecordingListener listener = new RecordingListener();
        AlphaOverlayChatClient.ScreenSnapshot captured = new AlphaOverlayChatClient.ScreenSnapshot(
            PhoneUsePeer.TARGET, "Firefox", null, false, false, "Captured before the request", 1);
        try (var peer = new PhoneUsePeer(captured.packageName); var client = new AlphaOverlayChatClient(app, listener)) {
            long requestedAt = Math.max(1, System.currentTimeMillis() - 1_000);
            JSONObject requested = phoneUseRequest(requestedAt, "ui_click");
            peer.liveRequest(requested);
            JSONObject malformed = phoneUseRequest(requestedAt, "ui_click").put("requestedAt", Long.toString(requestedAt));
            for (JSONObject invalid : List.of(
                phoneUseFrame("reply_ready", false, requested).put("code", "LEASE_REQUIRED"),
                phoneUseFrame("done", true, requested),
                phoneUseFrame("done", false, malformed))) {
                peer.stream(client, captured, invalid);
                assertTrue(listener.leaseRequests.isEmpty());
                assertTrue(peer.leasePosts.isEmpty());
            }

            peer.liveRequest(phoneUseRequest(requestedAt + 1, "ui_click"));
            peer.stream(client, captured, phoneUseFrame("done", false, requested));
            assertTrue(listener.leaseRequests.isEmpty());
            assertTrue(peer.leasePosts.isEmpty());
        }
    }

    // spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease"
    @Test
    public void namedPhoneUseApprovalLeavesTheFieldUntouchedUntilTheNextOwnerRequest() throws Exception {
        var captured = namedPhoneUseScreen();
        var named = AlphaOverlayChatClient.namedPhoneUse("Fill Search with a  synthetic draft");
        assertNotNull(named);
        assertNull(AlphaOverlayChatClient.namedPhoneUse("Please fill me in with today’s news"));
        var listener = new RecordingListener();
        var expanded = new AtomicBoolean(true);
        var observation = new AtomicReference<>(namedPhoneUseObservation(captured.packageName, 42));
        List<Boolean> published = new ArrayList<>();
        try (var peer = new PhoneUsePeer(captured.packageName); var client = new AlphaOverlayChatClient(app, listener)) {
            JSONObject request = phoneUseRequest(System.currentTimeMillis(), "ui_set_text");
            peer.liveRequest(request);
            peer.namedProbe = new JSONObject().put("status", "approval-required").put("request", request);
            client.runNamedPhoneUse(peer.origin, named, captured, true, false, () -> true, expanded::get, observation::get, current -> {
                published.add(current.live().getAsBoolean());
                return CompletableFuture.completedFuture(12);
            }, null);
            assertEquals(List.of("Allow Phone Use, then repeat your request."), listener.assistantReplies);
            assertEquals(1, listener.leaseRequests.size());
            assertEquals(1, peer.namedPosts.size());
            JSONObject probe = peer.namedPosts.get(0);
            assertEquals(5, probe.length());
            assertEquals("probe", probe.getString("phase"));
            assertEquals(12, probe.getInt("snapshotId"));
            assertEquals("Search", probe.getString("label"));
            assertFalse(probe.has("text"));

            var consent = listener.leaseRequests.get(0).consent();
            assertEquals(AlphaOverlayChatClient.LeaseOutcome.GRANTED, client.approveControlLease(peer.channel, consent, () -> true));
            assertEquals(1, peer.namedPosts.size());

            peer.namedProbe = namedReady();
            peer.afterNamedAct = () -> {
                expanded.set(false);
                observation.set(namedPhoneUseObservation(captured.packageName, 42));
            };
            peer.namedReceipt = new JSONObject().put("status", "done").put("postSnapshotId", 13).put("textVerified", true);
            client.runNamedPhoneUse(peer.origin, named, captured, true, false, () -> true, expanded::get, observation::get, current -> {
                published.add(current.live().getAsBoolean());
                return CompletableFuture.completedFuture(12);
            }, null);
            assertEquals(List.of("Allow Phone Use, then repeat your request.", "Filled the field."), listener.assistantReplies);
            assertEquals(3, peer.namedPosts.size());
            assertFalse(peer.namedPosts.get(1).has("text"));
            JSONObject act = peer.namedPosts.get(2);
            assertEquals("act", act.getString("phase"));
            assertEquals("a  synthetic draft", act.getString("text"));
            assertEquals("w42_n5", act.getString("nodeId"));
            assertEquals(12, act.getLong("snapshotId"));
            assertEquals(1, act.getLong("leaseId"));
            assertEquals(List.of(true, true), published);
        }
    }

    // spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease"
    @Test
    public void namedPhoneUseRequiresTheLiveSourceAndAnAttestedActionReceipt() throws Exception {
        var captured = namedPhoneUseScreen();
        var named = AlphaOverlayChatClient.namedPhoneUse("Press Search tabs");
        assertNotNull(named);
        var listener = new RecordingListener();
        var observationsPublished = new AtomicInteger();
        var assigned = new AtomicInteger(12);
        try (var peer = new PhoneUsePeer(captured.packageName); var client = new AlphaOverlayChatClient(app, listener)) {
            peer.liveRequest(JSONObject.NULL);
            peer.namedProbe = namedReady();
            var observation = new AtomicReference<>(namedPhoneUseObservation(captured.packageName, 42));
            Function<AlphaOverlayChatClient.NamedPublication, CompletableFuture<Integer>> publish = current -> {
                assertTrue(current.live().getAsBoolean());
                observationsPublished.incrementAndGet();
                return CompletableFuture.completedFuture(assigned.get());
            };
            client.runNamedPhoneUse(peer.origin, named, captured, false, false, () -> true, () -> true, observation::get, publish, null);
            assertTrue(peer.namedPosts.isEmpty());
            assertEquals(0, observationsPublished.get());

            assigned.set(11);
            client.runNamedPhoneUse(peer.origin, named, captured, true, false, () -> true, () -> true, observation::get, publish, null);
            assertEquals(1, peer.namedPosts.size());
            assertEquals(11, peer.namedPosts.get(0).getInt("snapshotId"));
            assigned.set(12);

            peer.afterNamedProbe = () -> observation.set(namedPhoneUseObservation(captured.packageName, 43));
            client.runNamedPhoneUse(peer.origin, named, captured, true, false, () -> true, () -> true, observation::get, publish, null);
            assertEquals(2, peer.namedPosts.size());
            assertEquals("probe", peer.namedPosts.get(1).getString("phase"));

            observation.set(namedPhoneUseObservation(captured.packageName, 42));
            peer.afterNamedProbe = () -> {};
            peer.namedReceipt = new JSONObject().put("status", "done").put("postSnapshotId", 12).put("pressAccepted", true);
            client.runNamedPhoneUse(peer.origin, named, captured, true, false, () -> true, () -> true, observation::get, publish, null);
            assertEquals("I couldn’t confirm that action. Check the app before trying again.", listener.assistantReplies.get(3));
            assertEquals(4, peer.namedPosts.size());
            assertFalse(peer.namedPosts.get(3).has("text"));

            peer.namedReceipt.put("postSnapshotId", 13);
            peer.afterNamedAct = () -> observation.set(namedPhoneUseObservation(captured.packageName, 43));
            client.runNamedPhoneUse(peer.origin, named, captured, true, false, () -> true, () -> true, observation::get, publish, null);
            assertEquals("Android accepted the button press.", listener.assistantReplies.get(4));

            observation.set(namedPhoneUseObservation(captured.packageName, 42));
            var active = new AtomicBoolean(true);
            peer.afterNamedAct = () -> active.set(false);
            client.runNamedPhoneUse(peer.origin, named, captured, true, false, active::get, () -> true, observation::get, publish, null);
            assertEquals(5, listener.assistantReplies.size());
            assertEquals(8, peer.namedPosts.size());
            assertEquals(5, observationsPublished.get());

            assertTrue(peer.channel.retire(1));
            assertTrue(peer.channel.open(2, "next", Path.of("/tmp/phone-use-next.sock")));
            try {
                client.runNamedPhoneUse(peer.origin, named, captured, true, false, () -> true, () -> true, observation::get, publish, null);
                assertEquals(1, listener.assistantErrors.size());
                assertEquals(8, peer.namedPosts.size());
                assertEquals(5, observationsPublished.get());
            } finally {
                peer.channel.retire(2);
            }
        }
    }

    @Test
    public void namedPhoneUseRequiresConfirmationWhenAskBeforeActingIsEnabled() throws Exception {
        var captured = namedPhoneUseScreen();
        var named = AlphaOverlayChatClient.namedPhoneUse("Fill Search with draft note");
        assertNotNull(named);
        var listener = new RecordingListener();
        var observation = new AtomicReference<>(namedPhoneUseObservation(captured.packageName, 42));
        try (var peer = new PhoneUsePeer(captured.packageName); var client = new AlphaOverlayChatClient(app, listener)) {
            client.setAskBeforeActingSupplierForTest(() -> true);
            peer.liveRequest(JSONObject.NULL);
            peer.namedProbe = namedReady();
            peer.namedReceipt = new JSONObject().put("status", "done").put("postSnapshotId", 13).put("textVerified", true);

            listener.nextProposalDecision.set(Boolean.FALSE);
            client.runNamedPhoneUse(peer.origin, named, captured, true, false, () -> true, () -> true, observation::get,
                current -> CompletableFuture.completedFuture(12), null);
            assertEquals(List.of("Fill \"Search\"?"), listener.reviewTitles);
            assertEquals(List.of("Declined."), listener.assistantReplies);
            assertEquals(1, peer.namedPosts.size());
            assertEquals("probe", peer.namedPosts.get(0).getString("phase"));

            listener.nextProposalDecision.set(Boolean.TRUE);
            client.runNamedPhoneUse(peer.origin, named, captured, true, false, () -> true, () -> true, observation::get,
                current -> CompletableFuture.completedFuture(12), null);
            assertEquals(2, listener.reviewTitles.size());
            assertEquals(List.of("Declined.", "Filled the field."), listener.assistantReplies);
            assertEquals(3, peer.namedPosts.size());
            assertEquals("act", peer.namedPosts.get(2).getString("phase"));
        }
    }

    private static AlphaOverlayChatClient.ScreenSnapshot namedPhoneUseScreen() {
        return new AlphaOverlayChatClient.ScreenSnapshot(PhoneUsePeer.TARGET, "Firefox", null, false, false, "", 1, 42);
    }

    private static AlphaAccessibilityService.CapturedObservation namedPhoneUseObservation(String packageName, int windowId) {
        return new AlphaAccessibilityService.CapturedObservation(0, packageName, "FixtureActivity", null,
            AlphaControlPolicy.ScreenProtection.ScreenClear, 1, windowId, List.of());
    }

    private static JSONObject namedReady() throws JSONException {
        return new JSONObject().put("status", "ready").put("snapshotId", 12).put("leaseId", 1).put("nodeId", "w42_n5");
    }

    private static JSONObject phoneUseRequest(long requestedAt, String operation) throws JSONException {
        return new JSONObject().put("packageName", PhoneUsePeer.TARGET)
            .put("requestedAt", requestedAt).put("requestedOp", operation);
    }

    private static JSONObject phoneUseFrame(String type, boolean provisional, JSONObject request) throws JSONException {
        var data = new JSONObject().put("code", "LEASE_REQUIRED").put("leaseRequest", request);
        var result = new JSONObject().put("action", "DEVICE_CONTROL").put("success", false).put("data", data);
        return new JSONObject().put("type", type).put("provisional", provisional)
            .put("fullText", "I need permission to use the phone.").put("actionResults", new JSONArray().put(result));
    }

    @Test
    public void phoneUseStopReachesBothAuthoritiesWhileChatIsBlocked() throws Exception {
        RecordingListener listener = new RecordingListener();
        try (var peer = new PhoneUsePeer(PhoneUsePeer.TARGET); var client = new AlphaOverlayChatClient(app, listener)) {
            peer.blockChat = true;
            peer.stopReplyCodes(200, 200);
            var workerField = AlphaOverlayChatClient.class.getDeclaredField("worker");
            workerField.setAccessible(true);
            var worker = (ExecutorService) workerField.get(client);
            var releaseWorker = new CountDownLatch(1);
            var prompt = worker.submit(() -> {
                try {
                    peer.stream(client, null);
                } finally {
                    assertTrue(releaseWorker.await(5, TimeUnit.SECONDS));
                }
                return null;
            });
            try {
                assertTrue(peer.chatOpened.await(5, TimeUnit.SECONDS));
                client.cancelControl(peer.channel);
                assertTrue(peer.stopRequests.await(5, TimeUnit.SECONDS));
                assertTrue(peer.chatClosed.await(5, TimeUnit.SECONDS));
                assertFalse(prompt.isDone());
                client.cancelControl(peer.channel);
                assertTrue(listener.controlStates.isEmpty());
                assertTrue(listener.controlStops.isEmpty());
                peer.releaseStop.countDown();
                assertTrue(listener.controlStopSettled.await(5, TimeUnit.SECONDS));
                assertTrue(listener.controlStateRead.await(5, TimeUnit.SECONDS));
                assertEquals(List.of(AlphaOverlayChatClient.ControlStopOutcome.STOPPED), listener.controlStops);
                assertEquals(List.of(false), listener.controlStates);
                assertEquals(2, peer.stopPosts.size());
                assertTrue(peer.stopPosts.stream().allMatch(body -> "kill_switch".equals(body.opt("reason")) && body.length() == 1));
            } finally {
                peer.releaseStop.countDown();
                peer.releaseChat.countDown();
                releaseWorker.countDown();
            }
            prompt.get(5, TimeUnit.SECONDS);
        }
    }

    // spec/app/control/overlay.md, "The agent's answer ends the stop as it says, or unknown, and the overlay asks the agent again at once"
    @Test
    public void aSilentPhoneUseStopReleasesBothRequestsAndTheOwnerCanStopAgain() throws Exception {
        var listener = new RecordingListener();
        try (var peer = new PhoneUsePeer(PhoneUsePeer.TARGET); var client = new AlphaOverlayChatClient(app, listener)) {
            peer.stopReplyCodes(200, 200);
            peer.state = new JSONObject().put("lease", new JSONObject().put("status", "LeaseActive")
                .put("packageName", PhoneUsePeer.TARGET)).toString();
            try {
                client.cancelControl(peer.channel);
                assertTrue(peer.stopRequests.await(5, TimeUnit.SECONDS));
                ShadowLooper.shadowMainLooper().idleFor(Duration.ofSeconds(11));
                assertEquals(List.of(AlphaOverlayChatClient.ControlStopOutcome.UNKNOWN), listener.controlStops);
                assertTrue(listener.controlStateRead.await(5, TimeUnit.SECONDS));
                assertEquals(List.of(true), listener.controlStates);
                assertTrue(peer.channel.policy().pending().isEmpty());
            } finally {
                peer.releaseStop.countDown();
            }
            client.cancelControl(peer.channel);
            assertTrue(listener.controlInactive.await(5, TimeUnit.SECONDS));
            assertEquals(List.of(true, false), listener.controlStates);
            assertEquals(List.of(AlphaOverlayChatClient.ControlStopOutcome.UNKNOWN,
                AlphaOverlayChatClient.ControlStopOutcome.STOPPED), listener.controlStops);
            assertEquals(4, peer.stopPosts.size());
        }
    }

    @Test
    public void phoneUseStopRefusalOrPartialAcknowledgmentNeverReportsInactive() throws Exception {
        for (var expected : List.of(AlphaOverlayChatClient.ControlStopOutcome.REFUSED, AlphaOverlayChatClient.ControlStopOutcome.UNKNOWN)) {
            RecordingListener listener = new RecordingListener();
            try (var peer = new PhoneUsePeer(PhoneUsePeer.TARGET); var client = new AlphaOverlayChatClient(app, listener)) {
                boolean refused = expected == AlphaOverlayChatClient.ControlStopOutcome.REFUSED;
                peer.stopReplyCodes(refused ? 403 : 200, refused ? 403 : 503);
                peer.releaseStop.countDown();
                client.cancelControl(peer.channel);
                assertTrue(listener.controlStopSettled.await(5, TimeUnit.SECONDS));
                assertEquals(List.of(expected), listener.controlStops);
                assertEquals(2, peer.stopPosts.size());
                assertTrue(listener.controlStates.isEmpty());
            }
        }
    }

    private static final class PhoneUsePeer implements AutoCloseable {
        private static final String TARGET = "org.mozilla.firefox";
        private static final String STREAM = "/api/conversations/fixture/messages/stream";
        private static final String STATE = "/api/alpha/control/state";
        private static final String LEASE = "/api/alpha/control/lease";
        private static final String STOP = "/api/alpha/control/stop";
        private static final String INTERRUPT = "/api/alpha-control/interrupt";
        private static final String NAMED = "/api/alpha-control/named";
        private final List<JSONObject> leasePosts = new CopyOnWriteArrayList<>();
        private final List<JSONObject> stopPosts = new CopyOnWriteArrayList<>();
        private final List<JSONObject> namedPosts = new CopyOnWriteArrayList<>();
        private final CountDownLatch chatOpened = new CountDownLatch(1);
        private final CountDownLatch chatClosed = new CountDownLatch(1);
        private final CountDownLatch releaseChat = new CountDownLatch(1);
        private final CountDownLatch stopRequests = new CountDownLatch(2);
        private final CountDownLatch releaseStop = new CountDownLatch(1);
        private final AgentChannel channel;
        private final AlphaHeadlessViewOpenHandler.ViewOrigin origin;
        private final String foregroundPackage;
        private volatile String state;
        private volatile String events;
        private volatile boolean blockChat;
        private volatile JSONObject leaseOverride = new JSONObject();
        private volatile int returnedSteps = 6;
        private volatile long returnedDurationMs = 60_000L;
        private volatile int stopCode;
        private volatile int interruptCode;
        private volatile JSONObject namedProbe;
        private volatile JSONObject namedReceipt;
        private volatile Runnable afterNamedProbe = () -> {};
        private volatile Runnable afterNamedAct = () -> {};

        private static JSONObject route(String method, String path) throws JSONException {
            return new JSONObject().put("method", method).put("path", path);
        }

        PhoneUsePeer(String foregroundPackage) throws JSONException {
            this.foregroundPackage = foregroundPackage;
            ChannelPolicy policy = new ChannelPolicy();
            assertTrue(policy.loadRouteTable(ChannelPolicy.CallerKind.RENDERER, new JSONArray()
                .put(route("POST", STREAM).put("stream", true))
                .put(route("GET", STATE))
                .put(route("POST", LEASE))
                .put(route("POST", STOP)).toString()));
            assertTrue(policy.loadRouteTable(ChannelPolicy.CallerKind.NATIVE, new JSONArray()
                .put(route("POST", INTERRUPT))
                .put(route("POST", NAMED).put("maxBodyBytes", 32768)).toString()));
            AgentSocketClient socket = new AgentSocketClient(path -> new AgentSocketClient.Link() {
                private final ByteArrayOutputStream written = new ByteArrayOutputStream();
                private volatile boolean blockedChat;
                @Override public OutputStream output() { return written; }
                @Override public InputStream input() throws IOException {
                    try {
                        var request = new JSONObject(written.toString(StandardCharsets.UTF_8));
                        if (blockChat && STREAM.equals(request.getJSONObject("payload").getString("path"))) {
                            blockedChat = true;
                            chatOpened.countDown();
                            awaitFixture(releaseChat);
                        }
                        return new ByteArrayInputStream(respond(request).getBytes(StandardCharsets.UTF_8));
                    } catch (JSONException malformed) {
                        throw new IOException(malformed);
                    }
                }
                @Override public void close() { if (blockedChat) chatClosed.countDown(); }
            }, System::nanoTime);
            channel = new AgentChannel(policy, socket);
            assertTrue(channel.open(1, "fixture-token", Path.of("/tmp/phone-use-fixture.sock")));
            origin = new AlphaHeadlessViewOpenHandler.ViewOrigin(channel);
        }

        void liveRequest(Object request) throws JSONException {
            var foreground = new JSONObject().put("packageName", foregroundPackage).put("activityName", "FixtureActivity")
                .put("protection", "ScreenClear").put("targetKind", "AllowedApp");
            state = new JSONObject().put("tier", "TierAccessibility").put("foreground", foreground)
                .put("lease", new JSONObject().put("status", "LeaseInactive")).put("leaseRequest", request)
                .put("needsReconcile", false).put("takeover", "TakeoverNone").put("pending", JSONObject.NULL)
                .put("killed", false).toString();
        }

        void stopReplyCodes(int stop, int interrupt) {
            stopCode = stop;
            interruptCode = interrupt;
        }

        void stream(AlphaOverlayChatClient client, AlphaOverlayChatClient.ScreenSnapshot captured, JSONObject... frames) throws Exception {
            StringBuilder text = new StringBuilder();
            for (JSONObject frame : frames) text.append("data: ").append(frame).append("\n\n");
            events = Base64.getEncoder().encodeToString(text.toString().getBytes(StandardCharsets.UTF_8));
            String prompt = "Use Firefox for this action";
            byte[] body = new JSONObject().put("text", prompt).toString().getBytes(StandardCharsets.UTF_8);
            client.streamTurn(channel, "fixture", body, captured, false, new AlphaOverlayChatClient.StreamedReply(prompt), 5_000, () -> true);
        }

        private String respond(JSONObject request) throws JSONException, IOException {
            String id = request.getString("id");
            JSONObject payload = request.getJSONObject("payload");
            String path = payload.getString("path");
            String method = payload.getString("method");
            if (STREAM.equals(path) && "POST".equals(method)) {
                return new JSONObject().put("id", id).put("stream", "response").put("status", 200)
                    .put("headers", new JSONObject().put("content-type", "text/event-stream")) + "\n"
                    + new JSONObject().put("id", id).put("stream", "chunk").put("dataBase64", events) + "\n"
                    + new JSONObject().put("id", id).put("stream", "complete") + "\n";
            }
            String body;
            int status = 200;
            if (STATE.equals(path) && "GET".equals(method)) {
                body = state;
            } else if (LEASE.equals(path) && "POST".equals(method)) {
                byte[] approval = Base64.getDecoder().decode(payload.getString("bodyBase64"));
                leasePosts.add(new JSONObject(new String(approval, StandardCharsets.UTF_8)));
                var lease = new JSONObject().put("status", "LeaseActive").put("packageName", TARGET)
                    .put("mode", "ModeForeground").put("displayId", 0).put("leaseId", 1).put("maxOps", returnedSteps)
                    .put("usedOps", 0).put("expiresAtMs", System.currentTimeMillis() + returnedDurationMs);
                JSONObject changed = leaseOverride;
                for (var keys = changed.keys(); keys.hasNext();) {
                    String key = keys.next();
                    lease.put(key, changed.get(key));
                }
                body = new JSONObject().put("lease", lease).toString();
                state = new JSONObject(state).put("lease", lease).put("leaseRequest", JSONObject.NULL).toString();
            } else if (NAMED.equals(path) && "POST".equals(method)) {
                var named = new JSONObject(new String(Base64.getDecoder().decode(payload.getString("bodyBase64")), StandardCharsets.UTF_8));
                namedPosts.add(named);
                boolean probe = "probe".equals(named.getString("phase"));
                JSONObject result = probe ? namedProbe : namedReceipt;
                if (result == null) throw new IOException("Unexpected named Phone Use phase");
                (probe ? afterNamedProbe : afterNamedAct).run();
                body = result.toString();
            } else if ((STOP.equals(path) || INTERRUPT.equals(path)) && "POST".equals(method)) {
                byte[] intent = Base64.getDecoder().decode(payload.getString("bodyBase64"));
                stopPosts.add(new JSONObject(new String(intent, StandardCharsets.UTF_8)));
                stopRequests.countDown();
                awaitFixture(releaseStop);
                status = STOP.equals(path) ? stopCode : interruptCode;
                var revoked = new JSONObject().put("status", "LeaseRevoked").put("packageName", TARGET)
                    .put("mode", "ModeForeground").put("displayId", 0);
                var stopped = new JSONObject().put("killed", true).put("lease", revoked)
                    .put("pending", JSONObject.NULL).put("leaseRequest", JSONObject.NULL);
                body = status == 200 ? stopped.toString() : "{\"error\":\"STOP_UNAVAILABLE\"}";
                if (status == 200) state = body;
            } else {
                throw new IOException("Unexpected Phone Use fixture route");
            }
            var result = new JSONObject().put("status", status).put("headers", new JSONObject()).put("body", body);
            return new JSONObject().put("id", id).put("ok", true).put("result", result) + "\n";
        }

        @Override public void close() { channel.retire(1); }

        private static void awaitFixture(CountDownLatch release) throws IOException {
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Phone Use fixture timed out");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Phone Use fixture interrupted", interrupted);
            }
        }
    }

    private static JSONObject steps(String... statuses) throws Exception {
        JSONArray steps = new JSONArray();
        for (String status : statuses) {
            boolean view = steps.length() == 2;
            steps.put(new JSONObject().put("name", view ? "VIEWS" : "NOTES_CREATE")
                .put("label", view ? "Using Maps" : "Using Notes").put("status", status));
        }
        return new JSONObject().put("type", "steps").put("steps", steps);
    }

    @Test
    public void voiceCaptureTargetsSupportedAlphaVoiceCloudPluginMethods() throws ClassNotFoundException {
        assertFalse(pluginMethodNames(AlphaLocalSpeechPlugin.class).contains("discardRecording"));
        Set<String> localMethods = pluginMethodNames(Class.forName("ai.alphacompute.alphaphone.AlphaCoreSpeechHost$HeadlessLocalSpeech"));
        assertTrue(localMethods.contains("discardRecording"));
        assertTrue(localMethods.contains("startRecording"));
        assertTrue(localMethods.contains("stopRecording"));
        assertTrue(localMethods.contains("cancelRecording"));
        assertTrue(localMethods.contains("transcribeLocalRecording"));
        assertTrue(localMethods.contains("synthesizeLocal"));
        assertTrue(localMethods.contains("play"));

        Set<String> cloudMethods = pluginMethodNames(AlphaCloudSpeechPlugin.class);
        assertFalse(cloudMethods.contains("startRecording"));
        assertFalse(cloudMethods.contains("stopRecording"));
        assertFalse(cloudMethods.contains("transcribeRecording"));
    }

    @Test
    public void refusedVoiceTransitionsRetireCaptureAndKeepPartialWords() {
        for (String refused : List.of("startRecording", "stopRecording", "transcribeLocalRecording")) {
            RecordingListener listener = new RecordingListener();
            AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
                if (answerDeviceDecoder(method, resolve)) return true;
                if (method.equals(refused)) return false;
                if (method.equals("stopRecording")) resolve.accept(new JSONObject(java.util.Map.of("recordingId", "r")));
                return true;
            });
            try {
                client.continueHandedOffVoice("", "first part", listener.transcripts::add);
                if (!refused.equals("startRecording")) assertTrue(client.finishAmbientRecording());
                assertFalse(client.isVoiceActivityActive());
                assertEquals(List.of("first part"), listener.drafts);
                assertTrue(listener.transcripts.isEmpty());
            } finally {
                client.close();
            }
        }
    }

    @org.robolectric.annotation.Implements(android.os.ResultReceiver.class)
    public static final class FrameworkResultReceiver {}

    private AlphaOverlayChatClient continuingClient(RecordingListener listener) {
        return new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
            if (answerDeviceDecoder(method, resolve)) return true;
            switch (method) {
                case "startRecording" -> resolve.accept(new JSONObject(java.util.Map.of(
                    "recordingId", "second-part", "status", "recording")));
                case "stopRecording", "discardRecording", "cancelRecording" -> resolve.accept(new JSONObject());
                case "transcribeLocalRecording" -> resolve.accept(new JSONObject(java.util.Map.of("text", "my calendar")));
                default -> throw new AssertionError(method);
            }
            return true;
        });
    }

    // spec/app/voice/index.md, "Story: Go where the conversation takes me"
    @Test
    public void handedOffSpeakerMuteDoesNotMuteTheMicrophoneOrOverrideAStrongerLocalMute() {
        for (boolean localMute : List.of(false, true)) {
            var listener = new RecordingListener();
            try (var client = continuingClient(listener)) {
                if (localMute) assertTrue(client.toggleSpeakerMuted());
                client.continueHandedOffVoice("first", "", listener.transcripts::add, null, !localMute, () -> true, false);
                ShadowLooper.shadowMainLooper().idle();
                assertTrue(client.isSpeakerMuted());
                assertTrue(client.recorderStarted());
                assertTrue(client.finishAmbientRecording());
                ShadowLooper.shadowMainLooper().idle();
                assertEquals(List.of("my calendar"), listener.transcripts);
                assertFalse(client.speakText("Private reply"));
                assertFalse(client.toggleSpeakerMuted());
            }
        }
    }

    // spec/app/voice/index.md, "Story: Hold a spoken conversation"
    // spec/app/voice/index.md, "What the owner says is shown as it is heard"
    @Test
    public void onlyTheSignedAssistantAndSheetGetOwnerBoundPartialRecognition() {
        var packages = Shadows.shadowOf(app.getPackageManager());
        var signer = new Signature("01");
        useOverlayFixtureSigner(packages.getInternalMutablePackageInfo(app.getPackageName()), signer);
        Shadows.shadowOf(app).denyPermissions(android.Manifest.permission.RECORD_AUDIO);
        int uid = 22_041;
        for (var caller : List.of(AlphaIpcContract.OS_OVERLAY_PACKAGE, "ai.alphacompute.native.assistant")) {
            installOverlayFixtureCaller(caller, signer, uid);
            var owner = AlphaRecognitionService.assistantOwner(app, uid);
            assertNotNull(caller, owner);
            assertFalse(new AlphaRecognitionService.CaptureSession(null, owner).canRead());
            packages.setPackagesForUid(uid, caller, "other.test");
            assertNull(AlphaRecognitionService.assistantOwner(app, uid));
            packages.setPackagesForUid(uid, caller);
            useOverlayFixtureSigner(packages.getInternalMutablePackageInfo(caller), new Signature("02"));
            assertNull(AlphaRecognitionService.assistantOwner(app, uid));
            uid++;
        }
        installOverlayFixtureCaller("ai.alphacompute.native.notes", signer, uid);
        assertNull(AlphaRecognitionService.assistantOwner(app, uid));
    }

    // spec/app/voice/index.md, "The floating pill respects the sheet's draft and the active reading"
    @Test
    public void missingFinalReceiverKeepsAnInterimPrefixUnsentButAllowsAReplyOnlyHandoff() {
        for (String prefix : List.of("Let me", "")) {
            var listener = new RecordingListener();
            try (var client = continuingClient(listener)) {
                client.continueHandedOffVoice("", prefix, listener.transcripts::add, null, () -> true);
                assertTrue(client.finishCurrentRecording());
                assertEquals(prefix.isEmpty() ? List.of("my calendar") : List.of(), listener.transcripts);
                assertEquals(prefix.isEmpty() ? List.of() : List.of("Let me my calendar"), listener.drafts);
                assertTrue(client.recorderReleased());
            }
        }
    }

    // spec/app/voice/index.md, "The floating pill respects the sheet's draft and the active reading"
    @Test
    @Config(shadows = FrameworkResultReceiver.class)
    public void verifiedSilenceIsNotEvidenceOfRecognizedWords() {
        var listener = new RecordingListener();
        var prefix = new AlphaVoiceContinuation.Sender(() -> {});
        try (var client = continuingClient(listener)) {
            client.continueHandedOffVoice("", "", listener.transcripts::add, prefix.transport(), () -> true);
            ShadowLooper.shadowMainLooper().idle();
            prefix.complete("");
            ShadowLooper.shadowMainLooper().idle();
            assertTrue(client.handoffConfirmed());
            assertFalse(client.handoffHasWords());
            assertTrue(client.finishAmbientRecording());
            ShadowLooper.shadowMainLooper().idle();
            assertEquals(List.of("my calendar"), listener.transcripts);
            assertTrue(listener.drafts.isEmpty());
            assertTrue(client.recorderReleased());
        }
    }

    // spec/app/voice/index.md, "The floating pill respects the sheet's draft and the active reading"
    @Test
    @Config(shadows = FrameworkResultReceiver.class)
    public void unresolvedAudioWithoutAPreviewKeepsLaterWordsUnsentInEitherOrder() {
        for (boolean finished : List.of(false, true)) {
            var listener = new RecordingListener();
            var prefix = new AlphaVoiceContinuation.Sender(() -> {});
            try (var client = continuingClient(listener)) {
                client.continueHandedOffVoice("", "", listener.transcripts::add, prefix.transport(), () -> true);
                ShadowLooper.shadowMainLooper().idle();
                assertTrue(client.handoffPending());
                if (finished) assertTrue(client.finishAmbientRecording());
                prefix.complete(null);
                ShadowLooper.shadowMainLooper().idle();
                assertFalse(client.handoffConfirmed());
                assertFalse(client.handoffPending());
                if (!finished) assertTrue(client.finishAmbientRecording());
                ShadowLooper.shadowMainLooper().idle();
                assertTrue(listener.transcripts.isEmpty());
                assertEquals(List.of("my calendar"), listener.drafts);
                assertTrue(client.recorderReleased());
            }
        }
    }

    @Test
    @Config(shadows = FrameworkResultReceiver.class)
    public void finalHandoffWordsReplaceThePartialOnceInEitherCompletionOrder() {
        for (boolean before : List.of(false, true)) {
            var listener = new RecordingListener();
            var releases = new AtomicInteger();
            var prefix = new AlphaVoiceContinuation.Sender(releases::incrementAndGet);
            try (var client = continuingClient(listener)) {
                client.continueHandedOffVoice("", "Let me", listener.transcripts::add, prefix.transport(), () -> true);
                ShadowLooper.shadowMainLooper().idle();
                assertTrue(client.recorderStarted());
                assertFalse(client.handoffConfirmed());
                assertTrue(client.handoffPending());
                if (before) {
                    prefix.complete("Let me check");
                    ShadowLooper.shadowMainLooper().idle();
                    assertTrue(client.handoffConfirmed());
                    assertTrue(client.handoffHasWords());
                    assertFalse(client.handoffPending());
                }
                assertTrue(client.finishAmbientRecording());
                if (!before) {
                    assertTrue(listener.transcripts.isEmpty());
                    prefix.complete("Let me check");
                }
                prefix.complete("another result");
                ShadowLooper.shadowMainLooper().idle();
                assertEquals(List.of("Let me check my calendar"), listener.transcripts);
                assertFalse(client.handoffConfirmed());
                assertFalse(client.handoffHasWords());
                assertTrue(listener.drafts.isEmpty());
                assertEquals(1, releases.get());
                assertFalse(client.isVoiceActivityActive());
            }
        }
    }

    // spec/app/voice/index.md, "Story: Hold a spoken conversation"
    @Test
    @Config(shadows = FrameworkResultReceiver.class)
    public void aQuotedDictationStaysADraftThroughAnotherSheetAndBack() {
        var listener = new RecordingListener();
        var prefix = new AlphaVoiceContinuation.Sender(() -> {});
        try (var client = continuingClient(listener)) {
            client.continueHandedOffVoice("", "Let me", listener.transcripts::add, prefix.transport(), () -> true, true);
            ShadowLooper.shadowMainLooper().idle();
            prefix.complete("Let me check");
            ShadowLooper.shadowMainLooper().idle();
            assertTrue(client.handoffConfirmed());
            long recording = client.voiceGeneration();
            client.toggleVoiceInput(listener.transcripts::add);
            client.carrySheetVoiceCapture(listener.transcripts::add);
            assertEquals(recording, client.voiceGeneration());
            assertTrue(client.finishAmbientRecording());
            ShadowLooper.shadowMainLooper().idle();
            assertEquals(List.of("Let me check my calendar"), listener.drafts);
            assertTrue(listener.transcripts.isEmpty());
        }
    }

    @Test
    @Config(shadows = FrameworkResultReceiver.class)
    public void aMissingPrefixBecomesADraftAndRetiredOrMutedSessionsCannotReceiveWords() {
        for (String outcome : List.of("timeout", "stop", "owner", "after-prefix", "mute", "overlap", "stop-recording")) {
            var listener = new RecordingListener();
            var releases = new AtomicInteger();
            var prefix = new AlphaVoiceContinuation.Sender(releases::incrementAndGet);
            var current = new AtomicBoolean(true);
            try (var client = continuingClient(listener)) {
                client.continueHandedOffVoice("", "Let me", listener.transcripts::add, prefix.transport(), current::get);
                ShadowLooper.shadowMainLooper().idle();
                if ("stop-recording".equals(outcome)) {
                    assertTrue(client.recorderStarted());
                    assertTrue(client.handoffPending());
                    client.stopActiveVoiceSession();
                    assertFalse(client.handoffPending());
                } else if ("mute".equals(outcome)) {
                    client.pauseVoiceCapture();
                    client.stopActiveVoiceSession();
                } else if ("overlap".equals(outcome)) {
                    var other = new AlphaVoiceContinuation.Sender(releases::incrementAndGet);
                    client.continueHandedOffVoice("", "wrong", listener.transcripts::add, other.transport(), current::get);
                    ShadowLooper.shadowMainLooper().idle();
                    assertEquals(1, releases.get());
                    client.stopActiveVoiceSession();
                } else {
                    if ("after-prefix".equals(outcome)) {
                        prefix.complete("Let me check");
                        ShadowLooper.shadowMainLooper().idle();
                        current.set(false);
                    }
                    assertTrue(client.finishAmbientRecording());
                    if ("stop".equals(outcome)) client.stopActiveVoiceSession();
                    if ("owner".equals(outcome)) current.set(false);
                    if ("timeout".equals(outcome)) ShadowLooper.shadowMainLooper().idleFor(Duration.ofSeconds(6));
                }
                prefix.complete("late");
                ShadowLooper.shadowMainLooper().idle();
                assertTrue(listener.transcripts.isEmpty());
                assertEquals("timeout".equals(outcome) ? List.of("Let me my calendar") : List.of(), listener.drafts);
                assertEquals("overlap".equals(outcome) ? 2 : 1, releases.get());
                assertFalse(client.isVoiceActivityActive());
                assertTrue(client.recorderReleased());
            }
        }
    }

    // spec/app/voice/index.md, "A phone call ends Talk quietly, and only the owner starts it again"
    @Test
    @Config(shadows = FrameworkResultReceiver.class)
    public void anIncomingCallDropsBothPendingAndConfirmedHandoffWordsAcrossCollapse() throws Exception {
        for (String phase : List.of("refused", "listening", "confirmed", "stopping")) {
            var listener = new RecordingListener();
            var releases = new AtomicInteger();
            var prefix = new AlphaVoiceContinuation.Sender(releases::incrementAndGet, listener.drafts::add);
            var drain = new AtomicReference<Consumer<JSONObject>>();
            var stop = new AtomicReference<Consumer<JSONObject>>();
            var starts = new AtomicInteger();
            try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
                if (answerDeviceDecoder(method, resolve)) return true;
                switch (method) {
                    case "startRecording" -> {
                        starts.incrementAndGet();
                        if ("refused".equals(phase)) reject.accept("call-active", "Voice is paused");
                        else resolve.accept(new JSONObject(java.util.Map.of("recordingId", "mic", "status", "recording")));
                    }
                    case "stopRecording" -> stop.set(resolve);
                    case "cancelRecording" -> drain.set(resolve);
                    default -> throw new AssertionError(method);
                }
                return true;
            })) {
                client.continueHandedOffVoice("", "First part", listener.transcripts::add, prefix.transport(), () -> true);
                ShadowLooper.shadowMainLooper().idle();
                if (!"refused".equals(phase)) {
                    client.onSheetCollapsed(true);
                    var call = new JSONObject().put("status", "failed").put("interrupted", "call-active");
                    client.handleSpeechEvent("recordingStopped", call.put("recordingId", "old"), 1);
                    assertTrue(client.recorderStarted());
                    if ("confirmed".equals(phase)) {
                        prefix.complete("Full sentence");
                        ShadowLooper.shadowMainLooper().idle();
                        assertTrue(client.handoffConfirmed());
                    }
                    if ("stopping".equals(phase)) assertTrue(client.finishCurrentRecording());
                    client.handleSpeechEvent("recordingStopped", call.put("recordingId", "mic"), 2);
                }
                assertFalse(client.isVoiceActivityActive());
                assertFalse(client.recorderReleased());
                drain.get().accept(new JSONObject());
                if (stop.get() != null) stop.get().accept(new JSONObject());
                prefix.complete("Late words");
                ShadowLooper.shadowMainLooper().idle();
                client.resumeVoiceCapture();
                assertEquals(1, starts.get());
                assertEquals(1, releases.get());
                assertTrue(client.recorderReleased());
                assertEquals("", listener.statusTexts.get(listener.statusTexts.size() - 1));
                assertTrue(listener.drafts.isEmpty());
                assertTrue(listener.transcripts.isEmpty());
            }
        }
    }

    @Test
    public void aCallRetiresOnlyTheSpokenTurnAndLeavesTypedWorkAlone() throws Exception {
        for (boolean spoken : List.of(false, true)) {
            checkCallInterruption(spoken, true);
            checkCallInterruption(spoken, false);
        }
    }

    private void checkCallInterruption(boolean spoken, boolean recording) throws Exception {
        var listener = new RecordingListener();
        var channel = voiceChannel();
        try (var client = continuingClient(listener)) {
            client.configureAgentForTest(() -> channel, () -> {}, ready -> () -> {}, 30_000L, 20L);
            client.sendPrompt("Show my day", null, false, spoken, null, null);
            var turn = client.draftRoute().turn();
            if (recording) {
                client.toggleAmbientVoiceInput(listener.transcripts::add);
                client.onSheetCollapsed(true);
                assertTrue(client.recorderStarted());
                client.handleSpeechEvent("recordingStopped", new JSONObject().put("recordingId", "second-part")
                    .put("status", "failed").put("interrupted", "call-active"), 1);
                assertEquals("", listener.statusTexts.get(listener.statusTexts.size() - 1));
            } else {
                assertFalse(client.recorderStarted());
                assertEquals(spoken, client.isSpokenTurnPending());
                client.interruptVoiceForCall();
                assertTrue(listener.statusTexts.isEmpty());
            }
            assertEquals(spoken, turn != client.draftRoute().turn());
            assertEquals(spoken ? 1 : 0, listener.spokenInterruptions);
            assertFalse(client.isVoiceActivityActive());
            client.interruptVoiceForCall();
            assertEquals(spoken ? 1 : 0, listener.spokenInterruptions);
            assertTrue(listener.drafts.isEmpty());
            assertTrue(listener.transcripts.isEmpty());
        }
    }

    @Test
    @Config(shadows = FrameworkResultReceiver.class)
    public void earlyFinishWhileAwaitingPreviousRecorderDrainAndFinalWordsCannotRestart() {
        var listener = new RecordingListener();
        var starts = new AtomicInteger();
        var drain = new AtomicReference<Consumer<JSONObject>>();
        var prefix = new AlphaVoiceContinuation.Sender(() -> {});
        try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
            if (answerDeviceDecoder(method, resolve)) return true;
            switch (method) {
                case "startRecording" -> starts.incrementAndGet();
                case "cancelRecording" -> drain.set(resolve);
                default -> throw new AssertionError(method);
            }
            return true;
        })) {
            client.toggleAmbientVoiceInput(listener.transcripts::add);
            client.stopActiveVoiceSession();
            client.continueHandedOffVoice("", "", listener.transcripts::add, prefix.transport(), () -> true);
            assertTrue(client.finishAmbientRecording());
            drain.get().accept(new JSONObject());
            prefix.complete("first words");
            ShadowLooper.shadowMainLooper().idle();
            assertEquals(1, starts.get());
            assertEquals(List.of("first words"), listener.drafts);
            assertTrue(listener.transcripts.isEmpty());
            assertTrue(client.recorderReleased());
            assertFalse(client.isVoiceActivityActive());
        }
    }

    @Test
    public void finishUsesOnlyTheAcquiredRecorderOnceAndNeverStartsAnother() {
        var listener = new RecordingListener();
        var methods = new ArrayList<String>();
        var acquired = new AtomicReference<Consumer<JSONObject>>();
        var finalWords = new AtomicReference<Consumer<JSONObject>>();
        try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
            if (answerDeviceDecoder(method, resolve)) return true;
            methods.add(method);
            switch (method) {
                case "startRecording" -> acquired.set(resolve);
                case "stopRecording" -> resolve.accept(new JSONObject(java.util.Map.of("recordingId", "current")));
                case "transcribeLocalRecording" -> finalWords.set(resolve);
                case "discardRecording", "cancelRecording" -> resolve.accept(new JSONObject());
                default -> throw new AssertionError(method);
            }
            return true;
        })) {
            assertFalse(client.finishCurrentRecording());
            client.toggleVoiceInput(listener.transcripts::add);
            assertFalse(client.finishCurrentRecording());
            acquired.get().accept(new JSONObject(java.util.Map.of("recordingId", "current", "status", "recording")));
            assertTrue(client.finishCurrentRecording());
            assertFalse(client.finishCurrentRecording());
            finalWords.get().accept(new JSONObject(java.util.Map.of("text", "heard")));
            finalWords.get().accept(new JSONObject(java.util.Map.of("text", "late")));
            assertFalse(client.finishCurrentRecording());
            assertEquals(List.of("heard"), listener.transcripts);
            assertEquals(List.of("startRecording", "stopRecording", "transcribeLocalRecording", "discardRecording"), methods);
        }
    }

    @Test
    public void recordingEvidenceRequiresTheCurrentMicrophoneAndItsActualRelease() throws Exception {
        var listener = new RecordingListener();
        var starts = new ArrayList<Consumer<JSONObject>>();
        var stops = new ArrayList<Consumer<JSONObject>>();
        try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
            if (answerDeviceDecoder(method, resolve)) return true;
            if ("startRecording".equals(method)) starts.add(resolve);
            if ("cancelRecording".equals(method)) stops.add(resolve);
            return true;
        })) {
            client.continueHandedOffVoice("", "", listener.transcripts::add);
            assertTrue(client.isVoiceActivityActive());
            assertFalse(client.recorderStarted());
            var first = new JSONObject().put("recordingId", "first").put("status", "recording");
            starts.get(0).accept(first);
            assertTrue(client.recorderStarted());
            assertFalse(client.recorderReleased());
            client.stopActiveVoiceSession();
            assertFalse(client.recorderStarted());
            assertFalse(client.recorderReleased());
            stops.get(0).accept(new JSONObject());
            assertTrue(client.recorderReleased());
            client.continueHandedOffVoice("", "", listener.transcripts::add);
            starts.get(0).accept(first);
            assertFalse(client.recorderStarted());
            starts.get(1).accept(new JSONObject().put("recordingId", "second").put("status", "recording"));
            stops.get(0).accept(new JSONObject());
            client.handleSpeechEvent("recordingStopped", new JSONObject().put("recordingId", "first"), 1L);
            assertTrue(client.recorderStarted());
            client.handleSpeechEvent("recordingStopped", new JSONObject().put("recordingId", "second").put("status", "failed"), 2L);
            assertFalse(client.recorderStarted());
            assertFalse(client.isVoiceActivityActive());
            assertTrue(listener.transcripts.isEmpty());
        }
    }

    @Test
    public void aSecondRecordingCanStartAfterSuccessFailureAndAutomaticStop() throws Exception {
        var listener = new RecordingListener();
        var draft = new AtomicReference<String>();
        var released = new ArrayList<String>();
        var attempt = new AtomicInteger();
        try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
            if (answerDeviceDecoder(method, resolve)) return true;
            switch (method) {
                case "startRecording" -> {
                    String next = "draft-" + attempt.incrementAndGet();
                    assertTrue("Previous draft still occupies the recorder", draft.compareAndSet(null, next));
                    resolve.accept(new JSONObject(java.util.Map.of("recordingId", next, "status", "recording")));
                }
                case "stopRecording" -> resolve.accept(new JSONObject(java.util.Map.of("recordingId", draft.get())));
                case "transcribeLocalRecording" -> {
                    if (attempt.get() == 2) reject.accept("unavailable", "Recognizer stopped");
                    else resolve.accept(new JSONObject(java.util.Map.of("text", "heard")));
                }
                case "discardRecording" -> {
                    String owned = options.optString("recordingId");
                    assertEquals(draft.getAndSet(null), owned);
                    released.add(owned);
                    resolve.accept(new JSONObject());
                }
                default -> throw new AssertionError(method);
            }
            return true;
        })) {
            for (int turn = 1; turn <= 4; turn++) {
                client.toggleAmbientVoiceInput(listener.transcripts::add);
                assertTrue(client.recorderStarted());
                if (turn == 3) {
                    client.handleSpeechEvent("recordingStopped", new JSONObject().put("recordingId", draft.get())
                        .put("status", "recorded"), 1L);
                } else assertTrue(client.finishAmbientRecording());
                assertTrue(client.recorderReleased());
                assertFalse(client.isVoiceActivityActive());
                assertNull(draft.get());
            }
            assertEquals(List.of("draft-1", "draft-2", "draft-3", "draft-4"), released);
            assertEquals(List.of("heard", "heard"), listener.transcripts);
        }
    }

    @Test
    public void stopAndEarlyFinishFencePendingAcquisitionAndDeferOnlyTheCurrentRestart() throws Exception {
        for (boolean finish : List.of(false, true)) {
            var listener = new RecordingListener();
            var starts = new ArrayList<Consumer<JSONObject>>();
            var cancels = new ArrayList<Consumer<JSONObject>>();
            try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
                if (answerDeviceDecoder(method, resolve)) return true;
                switch (method) {
                    case "startRecording" -> starts.add(resolve);
                    case "stopRecording" -> reject.accept("unavailable", "No recording is active");
                    case "cancelRecording" -> cancels.add(resolve);
                    default -> throw new AssertionError(method);
                }
                return true;
            })) {
                client.continueHandedOffVoice("", "unfinished", listener.transcripts::add);
                if (finish) assertTrue(client.finishAmbientRecording());
                else client.stopActiveVoiceSession();
                assertEquals(1, cancels.size());
                assertFalse(client.isVoiceActivityActive());
                assertFalse(client.recorderReleased());
                assertEquals(finish ? List.of("unfinished") : List.of(), listener.drafts);
                client.toggleAmbientVoiceInput(listener.transcripts::add);
                starts.get(0).accept(new JSONObject().put("recordingId", "old").put("status", "recording"));
                assertFalse(client.recorderStarted());
                assertEquals(1, starts.size());
                cancels.get(0).accept(new JSONObject());
                assertEquals(2, starts.size());
                starts.get(1).accept(new JSONObject().put("recordingId", "new").put("status", "recording"));
                assertTrue(client.recorderStarted());
                client.pauseVoiceCapture();
                client.resumeVoiceCapture();
                assertEquals(2, starts.size());
                client.stopActiveVoiceSession();
                cancels.get(1).accept(new JSONObject());
                assertTrue(client.recorderReleased());
                assertEquals(2, starts.size());
                assertFalse(client.isVoiceActivityActive());
                assertTrue(listener.transcripts.isEmpty());
            }
        }
    }

    @Test
    public void mutingDropsUnsentHandoffWordsAndStopCannotResume() {
        RecordingListener listener = new RecordingListener();
        var starts = new AtomicInteger();
        AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
            if (answerDeviceDecoder(method, resolve)) return true;
            if (method.equals("startRecording")) starts.incrementAndGet();
            if (method.equals("cancelRecording")) resolve.accept(new JSONObject());
            if (method.equals("stopRecording")) resolve.accept(new JSONObject(java.util.Map.of("recordingId", "r")));
            if (method.equals("transcribeLocalRecording")) resolve.accept(new JSONObject(java.util.Map.of("text", "second")));
            return true;
        });
        try {
            client.continueHandedOffVoice("", "first", listener.transcripts::add);
            long recording = client.voiceGeneration();
            client.pauseVoiceCapture();
            client.resumeVoiceCapture();
            client.resumeVoiceCapture();
            assertEquals(2, starts.get());
            assertEquals(BuildConfig.DEBUG ? recording + 1 : 0, client.voiceGeneration());
            assertTrue(client.finishAmbientRecording());
            client.continueHandedOffVoice("", "stale", listener.transcripts::add);
            client.pauseVoiceCapture();
            client.stopActiveVoiceSession();
            client.resumeVoiceCapture();
            assertFalse(client.isVoiceActivityActive());
            client.continueHandedOffVoice("", "", listener.transcripts::add);
            assertTrue(client.finishAmbientRecording());
            assertEquals(List.of("second", "second"), listener.transcripts);
            assertTrue(listener.drafts.isEmpty());
        } finally {
            client.close();
        }
    }

    // spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
    @Test public void aSignedAppPromptCannotStartOnAReplacementAgent() throws Exception {
        for (boolean beforeWorker : List.of(true, false)) {
            var owner = new AlphaAgentService.Session(1L, "owner");
            var replacement = new AlphaAgentService.Session(2L, "owner");
            var current = new AtomicReference<>(beforeWorker ? replacement : owner);
            var listener = new RecordingListener();
            var channel = voiceChannel();
            var socket = Path.of("/tmp/voice-fixture.sock");
            assertTrue(channel.open(1, "fixture-token", socket));
            try (var client = new AlphaOverlayChatClient(app, listener, null, null, null, current::get)) {
                client.configureAgentForTest(() -> channel, () -> {
                    assertFalse(beforeWorker);
                    current.set(replacement);
                    assertTrue(channel.retire(1));
                    assertTrue(channel.open(2, "next-token", socket));
                }, ready -> () -> {}, 500L, 20L);
                client.sendPrompt("Show my day", null, false, false, null, null, List.of(), "", () -> false, null, owner);
                assertTrue(listener.assistantSettled.await(5, TimeUnit.SECONDS));
                assertEquals(List.of("Agent session changed. Ask again from the app."), listener.assistantErrors);
                assertTrue(listener.assistantReplies.isEmpty());
            }
        }
    }

    private static AgentChannel voiceChannel() {
        return new AgentChannel(new ChannelPolicy(), new AgentSocketClient(path -> {
            throw new AssertionError("Dictation must not issue an agent request");
        }, System::nanoTime));
    }

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    @Test
    public void aBoundSheetCannotOpenOrResumeTheRecorderUnderAnotherLaunch() {
        for (String change : List.of("listening", "opening", "paused")) {
            var channel = voiceChannel();
            var socket = Path.of("/tmp/voice-fixture.sock");
            assertTrue(channel.open(1, "fixture-token", socket));
            Runnable replace = () -> {
                assertTrue(channel.retire(1));
                assertTrue(channel.open(2, "next-token", socket));
            };
            var listener = new RecordingListener();
            if ("listening".equals(change)) listener.onListening = replace;
            var opened = new AtomicReference<Consumer<JSONObject>>();
            var calls = new ArrayList<String>();
            try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
                if (answerDeviceDecoder(method, resolve)) return true;
                calls.add(method);
                if ("startRecording".equals(method)) opened.set(resolve);
                else if ("cancelRecording".equals(method)) resolve.accept(new JSONObject());
                else throw new AssertionError(method);
                return true;
            })) {
                client.configureAgentForTest(() -> channel, null, null, 500L, 20L);
                client.toggleVoiceInput(listener.transcripts::add);
                if ("opening".equals(change)) replace.run();
                if (opened.get() != null) opened.get().accept(new JSONObject(java.util.Map.of(
                    "recordingId", "mic", "status", "recording")));
                if ("paused".equals(change)) {
                    assertTrue(client.recorderStarted());
                    client.pauseVoiceCapture();
                    replace.run();
                    client.resumeVoiceCapture();
                }
                assertEquals(change, "listening".equals(change) ? List.of() : List.of("startRecording", "cancelRecording"), calls);
                assertFalse(client.isVoiceActivityActive());
                assertTrue(client.recorderReleased());
                assertTrue(listener.transcripts.isEmpty());
            }
        }
    }

    static boolean answerDeviceDecoder(String method, Consumer<JSONObject> resolve) {
        if (!"localSpeechStatus".equals(method)) return false;
        resolve.accept(new JSONObject(java.util.Map.of("ready", true, "execution", "device")));
        return true;
    }

    // spec/app/voice/index.md, "On-device Talk audio stays in the current owner's native capture and resident recognizer"
    @Test
    public void offlineRecorderWaitsForItsOwnFullDecoderAndNeverStartsAfterRetirement() {
        for (var test : List.of("ready", "tts", "foreign", "coerced", "missing", "refused", "late", "timeout", "owner",
            "before-deadline", "stalled-main")) {
            var listener = new RecordingListener();
            var allowed = new AtomicBoolean(true);
            var pending = new AtomicReference<Consumer<JSONObject>>();
            var probe = new AtomicReference<String>();
            var starts = new AtomicInteger();
            var cancellations = new AtomicInteger();
            try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
                assertEquals("AlphaVoiceCloud", plugin);
                switch (method) {
                    case "localSpeechStatus" -> {
                        assertEquals(id, options.opt("requestId"));
                        assertEquals(false, options.opt("ttsOnly"));
                        assertEquals(false, options.opt("replace"));
                        probe.set(id);
                        pending.set(resolve);
                        if (test.equals("refused")) return false;
                    }
                    case "cancel" -> {
                        assertEquals(probe.get(), options.opt("requestId"));
                        cancellations.incrementAndGet();
                        resolve.accept(new JSONObject());
                    }
                    case "startRecording" -> {
                        starts.incrementAndGet();
                        resolve.accept(new JSONObject(java.util.Map.of("status", "recording", "recordingId", id)));
                    }
                    case "cancelRecording" -> resolve.accept(new JSONObject());
                    default -> throw new AssertionError(method);
                }
                return true;
            })) {
                client.continueHandedOffVoice("conversation", "", listener.transcripts::add, null, allowed::get);
                assertNotNull(test, pending.get());
                assertEquals(test, 0, starts.get());
                if (test.equals("late")) client.stopActiveVoiceSession();
                if (test.equals("timeout")) ShadowLooper.shadowMainLooper().idleFor(Duration.ofSeconds(16));
                if (test.equals("before-deadline")) ShadowSystemClock.advanceBy(Duration.ofMillis(14_999));
                if (test.equals("stalled-main")) {
                    ShadowSystemClock.advanceBy(Duration.ofSeconds(15));
                    assertTrue(test, client.isVoiceActivityActive());
                }
                if (test.equals("owner")) allowed.set(false);
                JSONObject answer = new JSONObject(java.util.Map.of(
                    "ready", test.equals("coerced") ? "true" : Boolean.TRUE,
                    "execution", test.equals("foreign") ? "remote" : "device", "ttsOnly", test.equals("tts")));
                pending.get().accept(test.equals("missing") ? new JSONObject() : answer);
                answerDeviceDecoder("localSpeechStatus", pending.get());
                boolean admitted = test.equals("ready") || test.equals("before-deadline");
                assertEquals(test, admitted ? 1 : 0, starts.get());
                assertEquals(test, admitted, client.recorderStarted());
                if (test.equals("stalled-main")) assertFalse(test, client.isVoiceActivityActive());
                if (test.equals("late") || test.equals("timeout")) assertEquals(1, cancellations.get());
                client.stopActiveVoiceSession();
                assertTrue(test, client.recorderReleased());
                assertTrue(test, listener.transcripts.isEmpty());
            }
        }
    }

    @Test
    public void offlineVoiceBindsOnResumeAndReleasesOnlyWhenThatLaunchIsReplaced() {
        var channel = voiceChannel();
        var socket = Path.of("/tmp/voice-fixture.sock");
        var listener = new RecordingListener();
        var starts = new AtomicInteger();
        var cancels = new AtomicInteger();
        try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
            if (answerDeviceDecoder(method, resolve)) return true;
            switch (method) {
                case "startRecording" -> resolve.accept(new JSONObject(java.util.Map.of(
                    "recordingId", "mic-" + starts.incrementAndGet(), "status", "recording")));
                case "cancelRecording" -> {
                    cancels.incrementAndGet();
                    resolve.accept(new JSONObject());
                }
                default -> throw new AssertionError(method);
            }
            return true;
        })) {
            client.configureAgentForTest(() -> channel, null, null, 500L, 20L);
            client.toggleAmbientVoiceInput(listener.transcripts::add);
            assertTrue(channel.open(1, "fixture-token", socket));
            client.onResidentReady();
            assertTrue(client.recorderStarted());
            client.pauseVoiceCapture();
            assertEquals(1, cancels.get());
            client.resumeVoiceCapture();
            client.onResidentReady();
            assertTrue(client.recorderStarted());
            assertTrue(channel.retire(1));
            assertTrue(channel.open(2, "next-token", socket));
            client.onResidentReady();
            assertEquals(2, cancels.get());
            assertTrue(client.recorderReleased());
            assertFalse(client.isVoiceActivityActive());
            client.toggleVoiceInput(listener.transcripts::add);
            client.onResidentReady();
            assertEquals(3, starts.get());
            assertTrue(client.recorderStarted());
            client.stopActiveVoiceSession();
            assertTrue(client.recorderReleased());
            assertTrue(listener.transcripts.isEmpty());
            assertTrue(listener.drafts.isEmpty());
        }
    }

    @Test
    public void sheetAndPillKeepOfflineDictationButRefuseRetiredAudioAndLateTranscripts() {
        for (String change : List.of("before-recognition", "during-recognition", "owner", "unchanged", "offline", "first-start")) {
            var channel = voiceChannel();
            var socket = Path.of("/tmp/voice-fixture.sock");
            boolean offline = "offline".equals(change) || "first-start".equals(change);
            if (!offline) assertTrue(channel.open(1, "fixture-token", socket));
            var listener = new RecordingListener();
            var recognition = new AtomicReference<Consumer<JSONObject>>();
            var discarded = new ArrayList<String>();
            try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
                if (answerDeviceDecoder(method, resolve)) return true;
                switch (method) {
                    case "startRecording" -> resolve.accept(new JSONObject(java.util.Map.of("recordingId", "mic", "status", "recording")));
                    case "stopRecording" -> resolve.accept(new JSONObject());
                    case "transcribeLocalRecording" -> recognition.set(resolve);
                    case "discardRecording" -> discarded.add(options.optString("recordingId"));
                    default -> throw new AssertionError(method);
                }
                return true;
            })) {
                client.configureAgentForTest(() -> channel, null, null, 500L, 20L);
                if ("before-recognition".equals(change)) {
                    client.toggleAmbientVoiceInput(listener.transcripts::add);
                    assertTrue(channel.retire(1));
                } else {
                    client.toggleVoiceInput(listener.transcripts::add);
                    client.carrySheetVoiceCapture(listener.transcripts::add);
                }
                assertTrue(client.finishAmbientRecording());
                if ("before-recognition".equals(change)) assertNull(recognition.get());
                else {
                    if ("during-recognition".equals(change)) {
                        assertTrue(channel.retire(1));
                        assertTrue(channel.open(2, "next-token", socket));
                    }
                    if ("first-start".equals(change)) assertTrue(channel.open(1, "fixture-token", socket));
                    if ("owner".equals(change)) client.invalidateResident();
                    recognition.get().accept(new JSONObject(java.util.Map.of("text", "my words")));
                }
                assertEquals(change, offline || "unchanged".equals(change) ? List.of("my words") : List.of(), listener.transcripts);
                assertEquals(List.of("mic"), discarded);
                assertTrue(listener.drafts.isEmpty());
                assertFalse(client.isVoiceActivityActive());
                assertTrue(client.recorderReleased());
            }
        }
    }

    @Test
    public void losingTheHandedOffSessionAsListeningIsAnnouncedNeverOpensTheMicrophone() {
        var listener = new RecordingListener();
        try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
            throw new AssertionError("Unexpected recorder dispatch: " + method);
        })) {
            client.continueHandedOffVoice("chat-before-switch", "", listener.transcripts::add, null,
                () -> !listener.listeningStates.contains(true));
            assertEquals(List.of(true, false), listener.listeningStates);
            assertFalse(client.isVoiceActivityActive());
            assertTrue(client.recorderReleased());
            assertTrue(listener.transcripts.isEmpty());
        }
    }

    @Test
    public void mutedHandoffKeepsItsLaunchGuardBeforeAndDuringRecorderReleaseAndRecognition() {
        for (String change : List.of("before-unmute", "main-mic", "while-draining", "while-recognizing", "unchanged")) {
            var listener = new RecordingListener();
            var epoch = new AtomicInteger(1);
            var starts = new AtomicInteger();
            var released = new AtomicReference<Consumer<JSONObject>>();
            var recognized = new AtomicReference<Consumer<JSONObject>>();
            try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
                if (answerDeviceDecoder(method, resolve)) return true;
                switch (method) {
                    case "startRecording" -> resolve.accept(new JSONObject(java.util.Map.of(
                        "recordingId", "mic-" + starts.incrementAndGet(), "status", "recording")));
                    case "cancelRecording" -> released.set(resolve);
                    case "stopRecording", "discardRecording" -> resolve.accept(new JSONObject());
                    case "transcribeLocalRecording" -> recognized.set(resolve);
                    default -> throw new AssertionError(method);
                }
                return true;
            })) {
                client.continueHandedOffVoice("dinner", "discard these words", listener.transcripts::add, null,
                    () -> epoch.get() == 1);
                client.toggleVoiceInput(listener.transcripts::add);
                client.carrySheetVoiceCapture(listener.transcripts::add);
                client.pauseVoiceCapture();
                if ("before-unmute".equals(change) || "main-mic".equals(change)) epoch.incrementAndGet();
                if ("main-mic".equals(change)) client.toggleAmbientVoiceInput(listener.transcripts::add);
                else client.resumeVoiceCapture();
                assertEquals(1, starts.get());
                assertFalse(client.isVoicePaused());
                if ("while-draining".equals(change)) epoch.incrementAndGet();
                released.get().accept(new JSONObject());
                boolean resumed = epoch.get() == 1;
                assertEquals(resumed ? 2 : 1, starts.get());
                assertEquals(resumed, client.finishAmbientRecording());
                if (resumed) {
                    if ("while-recognizing".equals(change)) epoch.incrementAndGet();
                    recognized.get().accept(new JSONObject(java.util.Map.of("text", "fresh words")));
                }
                assertEquals("unchanged".equals(change) ? List.of("fresh words") : List.of(), listener.transcripts);
                assertTrue(listener.drafts.isEmpty());
                assertFalse(client.isVoiceActivityActive());
                assertTrue(client.recorderReleased());
            }
        }
    }

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    @Test
    public void anInterruptBelongsToTheCurrentReplyAndCannotReopenAStoppedMicrophone() throws Exception {
        var calls = new CopyOnWriteArrayList<String>();
        try (var client = new AlphaOverlayChatClient(app, new RecordingListener(), (plugin, method, id, options, resolve, reject) -> {
            calls.add(method);
            if ("synthesizeLocal".equals(method)) resolve.accept(new JSONObject(java.util.Map.of("playbackId", id)));
            else resolve.accept(new JSONObject());
            return true;
        })) {
            assertTrue(client.speakText("First reply"));
            var queued = new FutureTask<Void>(client::interruptSpeechAndListen, null);
            new Thread(queued).start();
            queued.get(5, TimeUnit.SECONDS);
            assertTrue(client.speakText("Replacement"));
            ShadowLooper.shadowMainLooper().idle();
            assertTrue(client.isVoicePlaybackActive());
            client.stopActiveVoiceSession();
            client.interruptSpeechAndListen();
            assertFalse(client.isVoiceActivityActive());
            assertEquals(List.of("synthesizeLocal", "play", "cancel", "stopPlayback",
                "synthesizeLocal", "play", "cancel", "stopPlayback"), calls);
        }
    }

    @Test
    @Config(shadows = FrameworkResultReceiver.class)
    public void anInterruptedHandedOffReplyRequiresPlaybackReleaseBeforeAnotherRecording() {
        for (String outcome : List.of("released", "stopped", "owner", "refused", "synthesizing")) {
            var listener = new RecordingListener();
            var current = new AtomicBoolean(true);
            var starts = new AtomicInteger();
            var plays = new AtomicInteger();
            var synth = new AtomicReference<Consumer<JSONObject>>();
            var release = new AtomicReference<Consumer<JSONObject>>();
            try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
                if (answerDeviceDecoder(method, resolve)) return true;
                switch (method) {
                    case "startRecording" -> resolve.accept(new JSONObject(java.util.Map.of(
                        "recordingId", "mic-" + starts.incrementAndGet(), "status", "recording")));
                    case "stopRecording", "discardRecording", "cancel" -> resolve.accept(new JSONObject());
                    case "play" -> {
                        plays.incrementAndGet();
                        resolve.accept(new JSONObject());
                    }
                    case "transcribeLocalRecording" -> resolve.accept(new JSONObject(java.util.Map.of("text", "next")));
                    case "synthesizeLocal" -> synth.set(resolve);
                    case "stopPlayback" -> {
                        assertTrue(release.compareAndSet(null, resolve));
                        if ("refused".equals(outcome)) reject.accept("UNAVAILABLE", "Playback still active");
                    }
                    default -> throw new AssertionError(method);
                }
                return true;
            })) {
                var prefix = new AlphaVoiceContinuation.Sender(() -> {});
                client.continueHandedOffVoice("dinner", "first", listener.transcripts::add, prefix.transport(), current::get);
                prefix.complete("first");
                ShadowLooper.shadowMainLooper().idle();
                assertTrue(client.finishAmbientRecording());
                assertTrue(client.speakText("Checking now."));
                var playback = new JSONObject(java.util.Map.of("playbackId", "answer"));
                if (!"synthesizing".equals(outcome)) synth.get().accept(playback);
                client.interruptSpeechAndListen();
                client.interruptSpeechAndListen();
                assertEquals(1, starts.get());
                assertFalse(client.recorderStarted());
                assertNotNull(release.get());
                if ("stopped".equals(outcome)) client.stopActiveVoiceSession();
                if ("owner".equals(outcome)) current.set(false);
                synth.get().accept(playback);
                release.get().accept(new JSONObject());
                release.get().accept(new JSONObject());
                boolean resumed = "released".equals(outcome) || "synthesizing".equals(outcome);
                assertEquals("synthesizing".equals(outcome) ? 0 : 1, plays.get());
                assertEquals(resumed ? 2 : 1, starts.get());
                assertEquals(resumed, client.finishAmbientRecording());
                assertEquals(resumed ? List.of("first next", "next") : List.of("first next"), listener.transcripts);
                assertEquals(List.of(true, false), listener.playbackStates);
                assertFalse(client.isVoiceActivityActive());
            }
        }
    }

    @Test
    @Config(shadows = FrameworkResultReceiver.class)
    public void interruptingAHandedOffReplyCannotResumeAReplacedOrUnavailableSession() {
        for (String change : List.of("restarted", "unavailable", "unchanged")) {
            var listener = new RecordingListener();
            var changed = new AtomicBoolean();
            var starts = new AtomicInteger();
            try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
                if (answerDeviceDecoder(method, resolve)) return true;
                switch (method) {
                    case "startRecording" -> resolve.accept(new JSONObject(java.util.Map.of(
                        "recordingId", "mic-" + starts.incrementAndGet(), "status", "recording")));
                    case "stopRecording", "discardRecording", "cancel", "play", "stopPlayback" -> resolve.accept(new JSONObject());
                    case "synthesizeLocal" -> resolve.accept(new JSONObject(java.util.Map.of("playbackId", "spoken")));
                    case "transcribeLocalRecording" -> resolve.accept(new JSONObject(java.util.Map.of("text", "next")));
                    default -> throw new AssertionError(method);
                }
                return true;
            })) {
                var prefix = new AlphaVoiceContinuation.Sender(() -> {});
                client.continueHandedOffVoice("dinner", "first", listener.transcripts::add, prefix.transport(), () -> {
                    if (!changed.get()) return true;
                    if ("unavailable".equals(change)) throw new IllegalStateException("Service unavailable");
                    return "unchanged".equals(change);
                });
                prefix.complete("first");
                ShadowLooper.shadowMainLooper().idle();
                assertTrue(client.finishAmbientRecording());
                assertEquals(List.of("first next"), listener.transcripts);
                assertTrue(client.speakText("Checking now."));
                changed.set(true);
                client.interruptSpeechAndListen();
                boolean resumed = "unchanged".equals(change);
                assertEquals(resumed ? 2 : 1, starts.get());
                assertEquals(resumed, client.finishAmbientRecording());
                assertEquals(resumed ? List.of("first next", "next") : List.of("first next"), listener.transcripts);
                assertEquals(List.of(true, false), listener.playbackStates);
                assertTrue(listener.drafts.isEmpty());
                assertFalse(client.isVoiceActivityActive());
            }
        }
    }

    @Test
    public void failedHandoffRecognitionKeepsOnlyADraftAndDoesNotSendPartialSpeech() {
        RecordingListener listener = new RecordingListener();
        AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, callId, options, resolve, reject) -> {
            if (answerDeviceDecoder(method, resolve)) return true;
            if ("stopRecording".equals(method)) resolve.accept(new JSONObject());
            return true;
        });
        try {
            client.continueHandedOffVoice("", "unfinished sentence", listener.transcripts::add);
            assertTrue(client.finishAmbientRecording());
            assertEquals(List.of(), listener.transcripts);
            assertEquals(List.of("unfinished sentence"), listener.drafts);
            assertFalse(client.isVoiceActivityActive());
        } finally {
            client.close();
        }
    }

    @Test
    public void cloudVoiceModeUsesAlphaVoiceCloudAndStopResultRecordingId() throws Exception {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_VOICE_MODE, "cloud"));
        List<String> calls = new ArrayList<>();
        AtomicReference<Consumer<JSONObject>> deferredStartResolve = new AtomicReference<>();
        AtomicReference<String> transcribedRecordingId = new AtomicReference<>("");
        RecordingListener listener = new RecordingListener();

        AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, callId, options, resolve, reject) -> {
            if (answerDeviceDecoder(method, resolve)) return true;
            calls.add(plugin + "." + method);
            if ("startRecording".equals(method)) {
                deferredStartResolve.set(resolve);
                return true;
            }
            if ("stopRecording".equals(method)) {
                try {
                    resolve.accept(new JSONObject().put("recordingId", "rec-from-stop"));
                } catch (JSONException impossible) {
                    throw new AssertionError(impossible);
                }
                return true;
            }
            if ("transcribeLocalRecording".equals(method)) {
                transcribedRecordingId.set(options.optString("recordingId", ""));
                try {
                    resolve.accept(new JSONObject().put("text", "Hello from Alpha"));
                } catch (JSONException impossible) {
                    throw new AssertionError(impossible);
                }
                return true;
            }
            return true;
        });

        try {
            client.toggleVoiceInput(listener.transcripts::add);
            client.toggleVoiceInput(listener.transcripts::add);

            assertEquals(
                List.of(
                    "AlphaVoiceCloud.startRecording",
                    "AlphaVoiceCloud.stopRecording",
                    "AlphaVoiceCloud.transcribeLocalRecording",
                    "AlphaVoiceCloud.discardRecording"
                ),
                calls
            );
            assertEquals("rec-from-stop", transcribedRecordingId.get());
            assertEquals(List.of("Hello from Alpha"), listener.transcripts);
            assertFalse(listener.listeningStates.get(listener.listeningStates.size() - 1));

            int statesBeforeStaleStart = listener.listeningStates.size();
            deferredStartResolve.get().accept(new JSONObject().put("recordingId", "stale-start-id"));
            assertEquals(
                "Late startRecording resolve after stop must not flip UI back to listening",
                statesBeforeStaleStart,
                listener.listeningStates.size()
            );
        } finally {
            client.close();
        }
    }

    @Test
    public void overlayVoiceNormalizesSplitSpokenDomainsAndPreservesProse() {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_VOICE_MODE, "cloud"));
        RecordingListener listener = new RecordingListener();
        AtomicReference<String> nextTranscript = new AtomicReference<>("Can you open alphacompute. AI in the browser, please?");

        AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, callId, options, resolve, reject) -> {
            if (answerDeviceDecoder(method, resolve)) return true;
            if ("startRecording".equals(method)) {
                try {
                    resolve.accept(new JSONObject().put("recordingId", "rec-1"));
                } catch (JSONException impossible) {
                    throw new AssertionError(impossible);
                }
                return true;
            }
            if ("stopRecording".equals(method)) {
                try {
                    resolve.accept(new JSONObject().put("recordingId", "rec-1"));
                } catch (JSONException impossible) {
                    throw new AssertionError(impossible);
                }
                return true;
            }
            if ("transcribeLocalRecording".equals(method)) {
                try {
                    resolve.accept(new JSONObject().put("text", nextTranscript.get()));
                } catch (JSONException impossible) {
                    throw new AssertionError(impossible);
                }
                return true;
            }
            return true;
        });

        try {
            client.toggleVoiceInput(listener.transcripts::add);
            client.toggleVoiceInput(listener.transcripts::add);
            nextTranscript.set("Good morning. AI is changing everything.");
            client.toggleVoiceInput(listener.transcripts::add);
            client.toggleVoiceInput(listener.transcripts::add);

            assertEquals(
                List.of(
                    "Can you open alphacompute.ai in the browser, please?",
                    "Good morning. AI is changing everything."
                ),
                listener.transcripts
            );
        } finally {
            client.close();
        }
    }

    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    @Test
    public void sheetCollapseKeepsTheOwnersRecordingAndOnlyClosingAbandonsIt() throws JSONException {
        List<String> calls = new ArrayList<>();
        List<Consumer<JSONObject>> recordingStarts = new ArrayList<>();
        List<Consumer<JSONObject>> recognized = new ArrayList<>();
        List<String> recordingIds = new ArrayList<>();
        List<String> carried = new ArrayList<>();
        RecordingListener listener = new RecordingListener();
        AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, callId, options, resolve, reject) -> {
            if (answerDeviceDecoder(method, resolve)) return true;
            calls.add(plugin + "." + method);
            switch (method) {
                case "startRecording" -> recordingStarts.add(resolve);
                case "stopRecording" -> resolve.accept(new JSONObject());
                case "transcribeLocalRecording" -> {
                    recordingIds.add(options.optString("recordingId"));
                    recognized.add(resolve);
                }
            }
            return true;
        });

        try {
            client.toggleVoiceInput(listener.transcripts::add);
            recordingStarts.get(0).accept(new JSONObject().put("recordingId", "talk-capture"));
            client.onSheetCollapsed(true);
            client.carrySheetVoiceCapture(carried::add);
            assertEquals(List.of("AlphaVoiceCloud.startRecording"), calls);
            assertTrue(client.isVoiceActivityActive());
            assertTrue(listener.listeningStates.get(listener.listeningStates.size() - 1));

            client.toggleAmbientVoiceInput(transcript -> { throw new AssertionError(transcript); });
            recognized.get(0).accept(new JSONObject().put("text", "kept after the sheet closed"));
            assertEquals(List.of("kept after the sheet closed"), carried);
            assertTrue(listener.transcripts.isEmpty());

            client.toggleVoiceInput(listener.transcripts::add);
            recordingStarts.get(1).accept(new JSONObject().put("recordingId", "old-capture"));
            client.toggleVoiceInput(listener.transcripts::add);
            client.onSheetCollapsed();
            assertEquals("AlphaVoiceCloud.cancel", calls.get(calls.size() - 2));
            assertEquals("AlphaVoiceCloud.discardRecording", calls.get(calls.size() - 1));

            client.toggleVoiceInput(listener.transcripts::add);
            recordingStarts.get(2).accept(new JSONObject().put("recordingId", "current-capture").put("status", "recording"));
            recordingStarts.get(0).accept(new JSONObject().put("recordingId", "late-start"));
            recognized.get(1).accept(new JSONObject().put("text", "late transcript"));
            assertTrue(listener.transcripts.isEmpty());
            assertEquals("Listening…", listener.statusTexts.get(listener.statusTexts.size() - 1));
            client.toggleVoiceInput(listener.transcripts::add);
            assertEquals(List.of("talk-capture", "old-capture", "current-capture"), recordingIds);

            recognized.get(2).accept(new JSONObject().put("text", "current transcript"));
            recognized.get(2).accept(new JSONObject().put("text", "duplicate transcript"));
            assertEquals(List.of("current transcript"), listener.transcripts);
        } finally {
            client.close();
        }
    }

    @Test
    public void aSpokenTurnStillThinkingKeepsVoiceThroughACollapseUntilItSettles() throws Exception {
        AgentChannel unopened = new AgentChannel(new ChannelPolicy(), new AgentSocketClient(path -> {
            throw new IOException("agent not running");
        }, System::nanoTime));
        RecordingListener listener = new RecordingListener();
        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, callId, options, resolve, reject) -> true)) {
            client.configureAgentForTest(() -> unopened, () -> {}, ready -> () -> {}, 300L, 20L);
            client.sendPrompt("Open Signal and tell me when it is ready", null, false, true, null, null);
            assertTrue(client.isVoiceActivityActive());
            client.onSheetCollapsed(true);
            assertTrue(client.isVoiceActivityActive());
            assertTrue(listener.assistantSettled.await(5, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (client.isVoiceActivityActive() && System.nanoTime() < deadline) Thread.yield();
            assertFalse(client.isVoiceActivityActive());

            client.sendPrompt("Open Signal", null, false, true, null, null);
            client.stopActiveVoiceSession();
            assertFalse(client.isVoiceActivityActive());
            client.sendPrompt("Type this quietly", null, false, false, null, null);
            assertFalse(client.isVoiceActivityActive());
        }
    }

    // spec/app/voice/index.md, "Story: Hold a spoken conversation"
    @Test
    public void retiringSpeechDuringReplacementCannotRearmPlayback() throws Exception {
        for (String action : List.of("stop", "resident", "mute", "cancel", "close")) {
            var listener = new RecordingListener();
            var calls = new ArrayList<String>();
            var late = new AtomicReference<Consumer<JSONObject>>();
            var retire = new AtomicReference<Runnable>();
            try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
                if ("synthesizeLocal".equals(method)) {
                    calls.add(options.optString("text"));
                    late.set(resolve);
                } else if ("cancel".equals(method)) {
                    var stop = retire.getAndSet(null);
                    if (stop != null) stop.run();
                } else if ("play".equals(method)) {
                    throw new AssertionError("Retired speech reached playback");
                }
                return true;
            })) {
                assertTrue(client.speakText("Starting."));
                retire.set(switch (action) {
                    case "resident" -> client::invalidateResident;
                    case "mute" -> client::toggleSpeakerMuted;
                    case "cancel" -> client::cancelActiveTurn;
                    case "close" -> client::close;
                    default -> client::stopActiveVoiceSession;
                });
                assertFalse(action, client.speakText("Replaced."));
                assertNull(retire.get());
                late.get().accept(new JSONObject().put("playbackId", "retired"));
                assertEquals(action, List.of("Starting."), calls);
                assertEquals(action, List.of(true, false), listener.playbackStates);
                assertFalse(action, client.isVoiceActivityActive());
            }
        }
    }

    @Test
    public void queuedLocalReplyRequiresTheSameVoiceVisitWhenPlaybackStarts() throws Exception {
        for (String action : List.of("current", "stop", "resident", "replace")) {
            var listener = new RecordingListener();
            var calls = new ArrayList<String>();
            try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
                if ("synthesizeLocal".equals(method)) {
                    assertEquals(android.os.Looper.getMainLooper(), android.os.Looper.myLooper());
                    calls.add(options.optString("text"));
                    resolve.accept(new JSONObject());
                }
                return true;
            })) {
                client.sendPrompt("Describe the screen", null, false, true, null, null);
                assertTrue(listener.assistantSettled.await(5, TimeUnit.SECONDS));
                assertEquals(List.of("Turn on See screen to describe the active app screen."), listener.assistantReplies);
                assertTrue(calls.isEmpty());
                assertTrue(client.isVoiceActivityActive());
                if ("stop".equals(action)) client.stopActiveVoiceSession();
                if ("resident".equals(action)) client.invalidateResident();
                if ("replace".equals(action)) assertTrue(client.speakText("New answer."));
                ShadowLooper.shadowMainLooper().idle();
                assertEquals(action, switch (action) {
                    case "current" -> listener.assistantReplies;
                    case "replace" -> List.of("New answer.");
                    default -> List.of();
                }, calls);
            }
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    @Test
    public void screenDescriptionNeedsItsOriginalVisitBeforeSynthesisAndPlayback() throws Exception {
        for (String stage : List.of("current", "queued", "permission", "offer", "switched", "playing", "menu")) {
            var listener = new RecordingListener();
            var permitted = new AtomicBoolean(true);
            var visible = new AtomicBoolean(true);
            var ready = new AtomicReference<Consumer<JSONObject>>();
            var calls = new ArrayList<String>();
            try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
                calls.add(method);
                if ("synthesizeLocal".equals(method)) ready.set(resolve);
                else resolve.accept(new JSONObject());
                return true;
            })) {
                var access = new AlphaOverlayChatClient.CoreScreenAccess(permitted::get, () -> true, () -> false,
                    turn -> { throw new AssertionError("A description cannot start an action"); }, () -> null);
                var source = new AlphaOverlayChatClient.ScreenSnapshot("ai.alphacompute.browser", "Browser", null, false, true, "", 0);
                if ("menu".equals(stage)) {
                    assertTrue(client.speakText("Browser menu is open.", visible::get));
                } else {
                    client.sendPrompt("Describe the screen", source, true, true,
                        (current, reply) -> reply.accept(new AlphaNativeScreen.Description(new JSONObject(),
                            "Find in page is open.", visible::get)), access, () -> false, null);
                    assertTrue(listener.assistantSettled.await(5, TimeUnit.SECONDS));
                    assertEquals(List.of("Find in page is open."), listener.assistantReplies);
                }
                if ("queued".equals(stage)) visible.set(false);
                ShadowLooper.shadowMainLooper().idle();
                if ("queued".equals(stage)) {
                    assertTrue(calls.isEmpty());
                    assertFalse(client.isVoicePlaybackActive());
                    continue;
                }
                assertEquals(List.of("synthesizeLocal"), calls);
                if ("permission".equals(stage)) permitted.set(false);
                if ("offer".equals(stage) || "menu".equals(stage)) visible.set(false);
                if ("switched".equals(stage)) client.retireScreenSpeech();
                var audio = new JSONObject().put("playbackId", "screen");
                ready.get().accept(audio);
                if ("playing".equals(stage)) client.retireScreenSpeech();
                ready.get().accept(audio);
                assertEquals(stage, switch (stage) {
                    case "current" -> List.of("synthesizeLocal", "play");
                    case "playing" -> List.of("synthesizeLocal", "play", "cancel", "stopPlayback");
                    default -> List.of("synthesizeLocal", "cancel", "stopPlayback");
                }, calls);
                assertEquals(stage, "current".equals(stage), client.isVoicePlaybackActive());
            }
        }
    }

    @Test
    public void retiringScreenAccessCannotStopAnOrdinaryReplyOrAManualReading() throws Exception {
        for (boolean manual : List.of(false, true)) {
            var ready = new AtomicReference<Consumer<JSONObject>>();
            var calls = new ArrayList<String>();
            try (var client = new AlphaOverlayChatClient(app, new RecordingListener(), (plugin, method, id, options, resolve, reject) -> {
                calls.add(method);
                if ("synthesizeLocal".equals(method)) ready.set(resolve);
                else resolve.accept(new JSONObject());
                return true;
            })) {
                assertTrue(manual ? client.readMessageAloud("Earlier answer") : client.speakText("Ordinary reply"));
                client.retireScreenSpeech();
                ready.get().accept(new JSONObject().put("playbackId", "other"));
                client.retireScreenSpeech();
                assertEquals(List.of("synthesizeLocal", "play"), calls);
                assertTrue(client.isVoicePlaybackActive());
            }
        }
    }

    @Test
    public void synthesisFinishesOnceAndLatePlaybackFailureCannotEndANewerRequest() throws Exception {
        var listener = new RecordingListener();
        var ready = new ArrayList<Consumer<JSONObject>>();
        var failed = new ArrayList<Runnable>();
        var played = new ArrayList<String>();
        try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
            if ("synthesizeLocal".equals(method)) ready.add(resolve);
            if ("play".equals(method)) played.add(options.optString("playbackId"));
            if ("play".equals(method) || "synthesizeLocal".equals(method)) failed.add(() -> reject.accept("FAILED", "duplicate"));
            return true;
        })) {
            var result = new JSONObject().put("playbackId", "same");
            assertTrue(client.speakText("First."));
            ready.get(0).accept(result);
            ready.get(0).accept(result);
            failed.get(0).run();
            assertTrue(client.isVoiceActivityActive());
            assertEquals(List.of("same"), played);
            assertTrue(client.speakText("Second."));
            ready.get(1).accept(result);
            failed.get(1).run();
            assertTrue(client.isVoiceActivityActive());
            assertEquals(List.of("same", "same"), played);
            failed.get(3).run();
            assertFalse(client.isVoiceActivityActive());
            assertEquals(List.of(true, false, true, false), listener.playbackStates);
        }
    }

    @Test
    public void supersededNarrationCannotPlayAfterTheFinalReply() throws Exception {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_VOICE_MODE, "local"));
        List<java.util.function.Consumer<JSONObject>> synthesis = new ArrayList<>();
        List<String> played = new ArrayList<>();
        List<String> cancelled = new ArrayList<>();
        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, new RecordingListener(), (plugin, method, callId, options, resolve, reject) -> {
            if ("synthesizeLocal".equals(method)) synthesis.add(resolve);
            if ("play".equals(method)) played.add(options.optString("playbackId"));
            if ("cancel".equals(method)) cancelled.add(options.optString("requestId"));
            return true;
        })) {
            client.speakText("Sure.");
            client.speakText("Opened Maps.");
            synthesis.get(1).accept(new JSONObject().put("playbackId", "final"));
            synthesis.get(0).accept(new JSONObject().put("playbackId", "late-cue"));
            assertEquals(List.of("final"), played);
            assertEquals(1, cancelled.size());
        }
    }

    @Test
    public void speakTextTruncatesWithinLocalBridgeMaxLength() {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_VOICE_MODE, "local"));
        AtomicReference<String> spokenText = new AtomicReference<>("");
        RecordingListener listener = new RecordingListener();
        AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, callId, options, resolve, reject) -> {
            if ("synthesizeLocal".equals(method)) {
                spokenText.set(options.optString("text", ""));
                resolve.accept(new JSONObject());
            }
            return true;
        });

        try {
            client.speakText("x".repeat(750));
            assertEquals(500, spokenText.get().length());
        } finally {
            client.close();
        }
    }

    @Test
    public void resolveRecordingIdPrefersStopResultAndFallsBack() throws Exception {
        assertEquals(
            "from-stop",
            AlphaOverlayChatClient.resolveRecordingId(new JSONObject().put("recordingId", "from-stop"), "from-start")
        );
        assertEquals(
            "from-start",
            AlphaOverlayChatClient.resolveRecordingId(new JSONObject().put("recordingId", " "), "from-start")
        );
        assertEquals(
            "from-start",
            AlphaOverlayChatClient.resolveRecordingId(null, "from-start")
        );
        assertEquals("", AlphaOverlayChatClient.resolveRecordingId(null, null));
    }

    @Test
    public void resolveAppLabelMapsStandardHomeLaunchersAndCapitalizesHiddenFallbacks() {
        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, new RecordingListener())) {
            assertEquals("Home", client.resolveAppLabel("com.google.android.apps.nexuslauncher"));
            assertEquals("Home", client.resolveAppLabel("com.android.launcher3"));
            assertEquals("Home", client.resolveAppLabel("com.android.launcher"));
            assertEquals("Home", client.resolveAppLabel("  com.sec.android.app.launcher  "));
            assertEquals("Hiddenapp", client.resolveAppLabel("com.example.hiddenapp"));
            assertEquals("", client.resolveAppLabel(""));
            assertEquals("", client.resolveAppLabel(null));
        }
    }

    @Test
    public void headlessOverlayQueuesPendingAssistExpandUntilAttachOrExpiry() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.expandFromAssist("widget", "Check weather", false);
            ShadowLooper.shadowMainLooper().idle();
            assertTrue(controller.hasPendingExpand());
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(AlphaFloatingOverlayController.PENDING_EXPAND_TTL_MS));
            assertFalse("A queued assist expand must expire when the overlay never attaches", controller.hasPendingExpand());

            controller.expandFromAssist("widget", "Check weather", false);
            ShadowLooper.shadowMainLooper().idle();
            assertTrue("Assist expand before window attach should queue pending expand", controller.hasPendingExpand());
            assertFalse(controller.isSheetExpanded());

            controller.attachFallbackService(app);
            ShadowLooper.shadowMainLooper().idle();
            assertFalse("Queued assist expand should flush immediately on overlay attach", controller.hasPendingExpand());
            assertTrue("Overlay sheet should expand after flushing queued assist request", controller.isSheetExpanded());
        } finally {
            controller.detachFallbackService(app);
            ShadowLooper.shadowMainLooper().idle();
            ShadowSettings.setCanDrawOverlays(false);
        }
    }

    @Test
    public void preserveVoiceOnCollapseKeepsAmbientCaptureAcrossAppSwitchAndExplicitStopCancels() throws JSONException {
        List<String> calls = new ArrayList<>();
        List<Consumer<JSONObject>> recognition = new ArrayList<>();
        RecordingListener listener = new RecordingListener();
        AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, callId, options, resolve, reject) -> {
            if (answerDeviceDecoder(method, resolve)) return true;
            calls.add(plugin + "." + method);
            if ("startRecording".equals(method) || "stopRecording".equals(method)) {
                try {
                    resolve.accept(new JSONObject().put("recordingId", "rec-live"));
                } catch (JSONException impossible) {
                    throw new AssertionError(impossible);
                }
            }
            if ("transcribeLocalRecording".equals(method)) recognition.add(resolve);
            if ("cancelRecording".equals(method)) resolve.accept(new JSONObject());
            return true;
        });

        try {
            client.toggleAmbientVoiceInput(listener.transcripts::add);
            assertTrue(client.isVoiceActivityActive());
            client.carrySheetVoiceCapture(transcript -> { throw new AssertionError(transcript); });
            client.onSheetCollapsed(true);
            assertEquals(List.of("AlphaVoiceCloud.startRecording"), calls);
            assertTrue(client.isVoiceActivityActive());

            client.toggleAmbientVoiceInput(transcript -> { throw new AssertionError(transcript); });
            client.onSheetCollapsed(true);
            assertTrue(client.isVoiceActivityActive());
            recognition.get(0).accept(new JSONObject().put("text", "kept across app switch"));
            assertEquals(List.of("kept across app switch"), listener.transcripts);
            assertFalse(client.isVoiceActivityActive());

            client.toggleAmbientVoiceInput(listener.transcripts::add);
            client.stopActiveVoiceSession();
            assertEquals("AlphaVoiceCloud.cancelRecording", calls.get(calls.size() - 1));
            assertFalse(client.isVoiceActivityActive());

            client.toggleAmbientVoiceInput(listener.transcripts::add);
            client.toggleAmbientVoiceInput(listener.transcripts::add);
            client.stopActiveVoiceSession();
            assertEquals("AlphaVoiceCloud.cancel", calls.get(calls.size() - 2));
            assertEquals("AlphaVoiceCloud.discardRecording", calls.get(calls.size() - 1));
            recognition.get(1).accept(new JSONObject().put("text", "late transcript"));
            assertEquals(List.of("kept across app switch"), listener.transcripts);
            assertFalse(client.isVoiceActivityActive());
        } finally {
            client.close();
        }
    }

    // spec/app/voice/index.md, "The floating pill respects the sheet's draft and the active reading"
    @Test
    public void cloudVoiceModeSpeaksRepliesAndTracksPlaybackState() throws Exception {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_VOICE_MODE, "cloud"));
        List<String> played = new ArrayList<>();
        List<String> requests = new ArrayList<>();
        RecordingListener listener = new RecordingListener();
        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener, (plugin, method, callId, options, resolve, reject) -> {
            if ("synthesizeLocal".equals(method)) {
                requests.add(options.optString("requestId"));
                try {
                    resolve.accept(new JSONObject().put("playbackId", "cloud-reply-" + requests.size()));
                } catch (JSONException impossible) {
                    throw new AssertionError(impossible);
                }
            }
            if ("play".equals(method)) {
                played.add(options.optString("playbackId"));
                resolve.accept(new JSONObject());
            }
            return true;
        })) {
            client.speakText("Opening Signal now.");
            assertEquals(List.of("cloud-reply-1"), played);
            assertEquals(List.of(true), listener.playbackStates);
            assertTrue(client.isVoiceActivityActive());
            client.onSheetCollapsed(true);
            assertEquals(List.of(true), listener.playbackStates);

            client.handleSpeechEvent("playbackStopped", new JSONObject().put("playbackId", "an-earlier-reply"), 0L);
            assertTrue(client.isVoiceActivityActive());
            client.handleSpeechEvent("playbackEnded", new JSONObject().put("playbackId", "cloud-reply-1"), 0L);
            assertEquals(List.of(true, false), listener.playbackStates);
            assertFalse(client.isVoiceActivityActive());

            client.speakText("Opening Signal again.");
            assertTrue(client.isVoiceActivityActive());
            assertEquals(List.of("cloud-reply-1", "cloud-reply-2"), played);
            client.handleSpeechEvent("playbackStopped", new JSONObject().put("requestId", requests.get(0)), 0L);
            client.handleSpeechEvent("playbackFailed", new JSONObject(), 0L);
            client.handleSpeechEvent("playbackEnded", new JSONObject()
                .put("playbackId", played.get(0)).put("requestId", requests.get(1)), 0L);
            client.handleSpeechEvent("playbackEnded", new JSONObject()
                .put("playbackId", played.get(1)).put("requestId", requests.get(0)), 0L);
            assertTrue(client.isVoicePlaybackActive());
            client.handleSpeechEvent("playbackStopped", new JSONObject().put("requestId", requests.get(1)), 0L);
            assertEquals(List.of(true, false, true, false), listener.playbackStates);
            assertFalse(client.isVoiceActivityActive());
        }
    }

    @Test
    public void foregroundServiceTypePromotesMicrophoneOnlyWithPermissionAndMediaPlaybackDuringSpeech() {
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            AlphaFloatingOverlayService.resolveForegroundServiceTypes(false, false, false)
        );
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            AlphaFloatingOverlayService.resolveForegroundServiceTypes(false, true, false)
        );
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            AlphaFloatingOverlayService.resolveForegroundServiceTypes(true, true, false)
        );
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE | ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            AlphaFloatingOverlayService.resolveForegroundServiceTypes(false, true, true)
        );
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                | ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            AlphaFloatingOverlayService.resolveForegroundServiceTypes(true, true, true)
        );
    }

    @Test
    public void managedWorkProfileAndBackgroundUserNeverStartFloatingOverlayService() {
        android.os.UserManager users = app.getSystemService(android.os.UserManager.class);
        assertNotNull(users);
        org.robolectric.shadows.ShadowUserManager shadowUsers = org.robolectric.Shadows.shadowOf(users);
        shadowUsers.setUserForeground(true);
        shadowUsers.setManagedProfile(false);
        try {
            assertTrue(AlphaFloatingOverlayService.isForegroundPrimaryUser(app));

            shadowUsers.setUserForeground(false);
            assertFalse(AlphaFloatingOverlayService.isForegroundPrimaryUser(app));
            assertFalse(AlphaFloatingOverlayService.start(app));
            assertNull(org.robolectric.Shadows.shadowOf(app).getNextStartedService());

            org.robolectric.android.controller.ServiceController<AlphaFloatingOverlayService> bgController =
                org.robolectric.Robolectric.buildService(AlphaFloatingOverlayService.class).create();
            int bgStartMode = bgController.get().onStartCommand(
                new android.content.Intent(app, AlphaFloatingOverlayService.class),
                0,
                7
            );
            assertEquals(android.app.Service.START_NOT_STICKY, bgStartMode);
            bgController.destroy();

            shadowUsers.setUserForeground(true);
            shadowUsers.setManagedProfile(true);
            assertFalse(AlphaFloatingOverlayService.isForegroundPrimaryUser(app));
            assertFalse(AlphaFloatingOverlayService.start(app));
            assertNull(org.robolectric.Shadows.shadowOf(app).getNextStartedService());

            org.robolectric.android.controller.ServiceController<AlphaFloatingOverlayService> workController =
                org.robolectric.Robolectric.buildService(AlphaFloatingOverlayService.class).create();
            int workStartMode = workController.get().onStartCommand(
                new android.content.Intent(app, AlphaFloatingOverlayService.class),
                0,
                8
            );
            assertEquals(android.app.Service.START_NOT_STICKY, workStartMode);
            workController.destroy();
        } finally {
            shadowUsers.setManagedProfile(false);
            shadowUsers.setUserForeground(true);
        }
    }

    @Test
    public void floatingOverlayStaysVisibleOverNativeAppsHidesOverSensitivePackagesAndClassifiesModes() throws Exception {
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            ShadowLooper.shadowMainLooper().idle();
            assertFalse(controller.isSensitiveHidden());
            assertEquals(AlphaFloatingOverlayController.AppMode.STANDARD, controller.currentAppMode());

            for (String nativePackage : List.of(
                "ai.alphacompute.os.settings",
                "ai.alphacompute.native.assistant",
                "ai.alphacompute.native.phone",
                "ai.alphacompute.native.messages",
                "ai.alphacompute.native.notes"
            )) {
                controller.onForegroundWindowChanged(nativePackage, "MainActivity", false, false);
                ShadowLooper.shadowMainLooper().idle();
                assertFalse("Expected overlay visible over " + nativePackage, controller.isSensitiveHidden());
            }

            assertEquals(AlphaFloatingOverlayController.AppMode.ASSISTANT,
                AlphaFloatingOverlayController.resolveAppMode("ai.alphacompute.native.assistant", "AssistantActivity"));
            assertEquals(AlphaFloatingOverlayController.AppMode.CALL,
                AlphaFloatingOverlayController.resolveAppMode("ai.alphacompute.native.phone", "InCallActivity"));
            assertEquals(AlphaFloatingOverlayController.AppMode.CAMERA,
                AlphaFloatingOverlayController.resolveAppMode("ai.alphacompute.camera", "SuiteAppActivity"));
            assertEquals(AlphaFloatingOverlayController.AppMode.NAVIGATION,
                AlphaFloatingOverlayController.resolveAppMode("ai.alphacompute.maps", "SuiteAppActivity"));
            assertEquals(AlphaFloatingOverlayController.AppMode.NATIVE_APP,
                AlphaFloatingOverlayController.resolveAppMode("ai.alphacompute.native.notes", "NotesActivity"));
            assertTrue(AlphaFloatingOverlayController.AppMode.CAMERA.compactPill());
            assertTrue(AlphaFloatingOverlayController.AppMode.CALL.compactPill());
            assertTrue(AlphaFloatingOverlayController.AppMode.NAVIGATION.compactPill());
            assertFalse(AlphaFloatingOverlayController.AppMode.NATIVE_APP.compactPill());

            try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, new RecordingListener())) {
                client.setForegroundAppMode(AlphaFloatingOverlayController.AppMode.CAMERA.wireName());
                AlphaOverlayChatClient.ScreenSnapshot snap = new AlphaOverlayChatClient.ScreenSnapshot(
                    "ai.alphacompute.camera", "Camera", null, false, false, "Camera view", 1
                );
                JSONObject payload = client.existingTurnPayload("Take a photo", snap, true, false);
                assertEquals("camera", payload.getJSONObject("metadata").getJSONObject("overlayContext").getString("appMode"));
            }

            for (String sensitivePackage : List.of(
                "ai.alphacompute.os.overlay",
                "com.android.packageinstaller",
                "com.x8bit.bitwarden"
            )) {
                controller.onForegroundWindowChanged(sensitivePackage, "MainActivity", false, false);
                ShadowLooper.shadowMainLooper().idle();
                assertTrue("Expected overlay hidden over " + sensitivePackage, controller.isSensitiveHidden());
            }

            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            ShadowLooper.shadowMainLooper().idle();
            assertFalse(controller.isSensitiveHidden());
        } finally {
            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            ShadowLooper.shadowMainLooper().idle();
        }
    }

    // spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
    @Test
    public void ambientPillFollowsTheHostAndLeavesActiveConversationsVisible() {
        assertFalse(AlphaFloatingOverlayController.shouldHideAmbientPill(
            true, true, true, false, false, AlphaFloatingOverlayController.Mode.PILL
        ));
        assertTrue(AlphaFloatingOverlayController.shouldHideAmbientPill(
            false, false, true, false, false, AlphaFloatingOverlayController.Mode.PILL
        ));
        assertTrue(AlphaFloatingOverlayController.shouldHideAmbientPill(
            false, true, false, false, false, AlphaFloatingOverlayController.Mode.PILL
        ));
        assertFalse(AlphaFloatingOverlayController.shouldHideAmbientPill(
            false, true, true, false, false, AlphaFloatingOverlayController.Mode.PILL
        ));
        assertTrue(AlphaFloatingOverlayController.shouldHideAmbientPill(
            false, true, true, true, false, AlphaFloatingOverlayController.Mode.PILL
        ));
        assertFalse(AlphaFloatingOverlayController.shouldHideAmbientPill(
            true, false, false, false, false, AlphaFloatingOverlayController.Mode.SHEET
        ));
        assertFalse(AlphaFloatingOverlayController.shouldHideAmbientPill(
            true, false, false, false, true, AlphaFloatingOverlayController.Mode.CONTROL_ACTIVE
        ));
        assertFalse(AlphaFloatingOverlayController.shouldHideAmbientPill(
            false, false, false, true, AlphaFloatingOverlayController.Mode.VOICE_ACTIVE
        ));
        assertTrue(AlphaFloatingOverlayController.shouldHideAmbientPill(
            false, true, true, false, false, AlphaFloatingOverlayController.Mode.HIDDEN
        ));
    }

    // spec/app/shell/index.md, "On Phone, Messages and Contacts the app's own bar stands in for Ask Alpha's bar at rest, and Core stows Ask Alpha to a pill beside it, until Ask Alpha rises"
    @Test
    public void floatingOverlayStowsOverSignedCommsAppBarsWithoutAccessibility() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var registryHost = Robolectric.buildService(AlphaContextRegistryService.class).create();
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            IBinder service = registryHost.get().onBind(new Intent(AlphaIpcContract.ACTION_CONTEXT_REGISTRY));
            IAlphaContextRegistry registry = IAlphaContextRegistry.Stub.asInterface(new Binder() {
                @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                    throws RemoteException {
                    return service.transact(code, data, reply, flags);
                }
            });
            controller.onAccessibilityDisconnected();
            controller.attachFallbackService(app);
            drainOverlayFrame();
            assertFalse(controller.isSheetExpanded());
            assertTrue(controller.isRootVisible());

            controller.expandFromAssist("widget", "Check status", false);
            drainOverlayFrame();
            assertTrue(controller.isSheetExpanded());
            assertTrue(controller.isRootVisible());

            controller.collapseToPill();
            drainOverlayFrame();
            assertFalse(controller.isSheetExpanded());
            assertTrue(controller.isRootVisible());

            var packages = Shadows.shadowOf(app.getPackageManager());
            var signer = new Signature("01");
            useOverlayFixtureSigner(packages.getInternalMutablePackageInfo(app.getPackageName()), signer);
            var comms = List.of("ai.alphacompute.native.phone", "ai.alphacompute.native.messages",
                "ai.alphacompute.phone", "ai.alphacompute.messages", "ai.alphacompute.contacts",
                "ai.alphacompute.native.contacts");
            var bars = new ArrayList<OverlayFixtureBar>();
            for (int index = 0; index < comms.size(); index++) {
                int uid = 22_001 + index;
                installOverlayFixtureCaller(comms.get(index), signer, uid);
                var bar = new OverlayFixtureBar(uid);
                bars.add(bar);
                bar.report(registry, true);
                drainOverlayFrame();
                assertTrue("Expected Ask Alpha stowed over " + comms.get(index), controller.isRootVisible() && controller.isPillStowed());
                assertFalse(controller.isSensitiveHidden());
                assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
                if (index < comms.size() - 1) {
                    bar.report(registry, false);
                    drainOverlayFrame();
                    assertTrue(controller.isRootVisible());
                }
            }
            OverlayFixtureBar phoneBar = bars.getFirst();
            OverlayFixtureBar contactsBar = bars.getLast();
            phoneBar.report(registry, false);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible() && controller.isPillStowed());
            phoneBar.report(registry, true);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible() && controller.isPillStowed());

            controller.expandFromAssist("widget", "Check status", false);
            drainOverlayFrame();
            assertTrue(controller.isSheetExpanded());
            assertTrue(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
            controller.collapseToPill();
            drainOverlayFrame();
            assertTrue(controller.isRootVisible() && controller.isPillStowed());

            controller.onVoicePlaybackState(true);
            drainOverlayFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.VOICE_ACTIVE, controller.currentMode());
            assertTrue(controller.isRootVisible());
            controller.onVoicePlaybackState(false);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible() && controller.isPillStowed());

            controller.onControlState(true, comms.getFirst(), "Phone", 1, 2);
            drainOverlayFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.CONTROL_ACTIVE, controller.currentMode());
            assertTrue(controller.isRootVisible());
            assertFalse(controller.isPillStowed());
            controller.onControlState(false, "", "", 0, 0);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible() && controller.isPillStowed());

            controller.unstowDockForTest();
            drainOverlayFrame();
            assertFalse(controller.isPillStowed());
            contactsBar.report(registry, true);
            drainOverlayFrame();
            assertFalse(controller.isPillStowed());

            var replacementContactsBar = new OverlayFixtureBar(contactsBar.uid());
            replacementContactsBar.report(registry, true);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible() && controller.isPillStowed());
            contactsBar.report(registry, false);
            drainOverlayFrame();
            assertTrue(controller.isPillStowed());
            replacementContactsBar.report(registry, false);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());
            assertFalse(controller.isPillStowed());
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

            var returningPhoneBar = new OverlayFixtureBar(phoneBar.uid());
            returningPhoneBar.report(registry, true);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible() && controller.isPillStowed());
            Shadows.shadowOf(returningPhoneBar.token()).getDeathRecipients().forEach(IBinder.DeathRecipient::binderDied);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());

            contactsBar.report(registry, true);
            new OverlayFixtureBar(contactsBar.uid(), new Binder(), SystemClock.elapsedRealtimeNanos()
                + TimeUnit.MINUTES.toNanos(1)).report(registry, true);
            installOverlayFixtureCaller("ai.alphacompute.native.phone.preview", signer, 22_010);
            new OverlayFixtureBar(22_010).report(registry, true);
            installOverlayFixtureCaller("ai.alphacompute.native.notes", signer, 22_011);
            new OverlayFixtureBar(22_011).report(registry, true);
            useOverlayFixtureSigner(packages.getInternalMutablePackageInfo(comms.getFirst()), new Signature("02"));
            new OverlayFixtureBar(phoneBar.uid()).report(registry, true);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());

            controller.onVoiceState(true, "Listening...");
            drainOverlayFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.VOICE_ACTIVE, controller.currentMode());
            assertTrue(controller.isRootVisible());

            controller.onForegroundWindowChanged("com.x8bit.bitwarden", "VaultActivity", false, false);
            drainOverlayFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.HIDDEN, controller.currentMode());
            assertFalse(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags());

            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            drainOverlayFrame();
            controller.onVoiceState(true, "Listening...");
            drainOverlayFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.VOICE_ACTIVE, controller.currentMode());

            KeyguardManager keyguard = app.getSystemService(KeyguardManager.class);
            ShadowKeyguardManager shadowKeyguard = Shadows.shadowOf(keyguard);
            shadowKeyguard.setKeyguardLocked(true);
            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            drainOverlayFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.HIDDEN, controller.currentMode());
            assertFalse(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags());
            shadowKeyguard.setKeyguardLocked(false);
        } finally {
            ShadowBinder.reset();
            registryHost.destroy();
            Shadows.shadowOf(app.getSystemService(KeyguardManager.class)).setKeyguardLocked(false);
            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            controller.detachFallbackService(app);
            drainOverlayFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    private static String assertSplitDockReport(AlphaFloatingOverlayController controller, boolean owner) {
        var output = new java.io.StringWriter();
        controller.dumpState(new java.io.PrintWriter(output));
        String report = output.toString();
        assertEquals(BuildConfig.DEBUG, report.contains("splitDockOwner=" + owner + " splitDockPolicyBlocked=" + owner));
        assertFalse(report.contains(AlphaIpcContract.OS_OVERLAY_PACKAGE));
        assertFalse(report.contains("screenCurrent=true"));
        assertFalse(report.contains("screenControlTarget=true"));
        return report;
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void signedSplitComposerKeepsItsOwnEditorWhenAccessibilityIsOff() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var users = Shadows.shadowOf(app.getSystemService(android.os.UserManager.class));
        users.setUserForeground(true);
        users.setUserUnlocked(true);
        var registryHost = Robolectric.buildService(AlphaContextRegistryService.class).create();
        ShadowSettings.setCanDrawOverlays(true);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        AlphaFloatingOverlayController previous =
            ReflectionHelpers.getStaticField(AlphaFloatingOverlayController.class, "instance");
        var controller = new AlphaFloatingOverlayController(app, null);
        ReflectionHelpers.setStaticField(AlphaFloatingOverlayController.class, "instance", controller);
        try {
            var registry = IAlphaContextRegistry.Stub.asInterface(registryHost.get().onBind(new Intent()));
            var packages = Shadows.shadowOf(app.getPackageManager());
            var signer = new Signature("01");
            useOverlayFixtureSigner(packages.getInternalMutablePackageInfo(app.getPackageName()), signer);
            installOverlayFixtureCaller(AlphaIpcContract.OS_OVERLAY_PACKAGE, signer, 22_025);
            controller.attachFallbackService(app);
            drainOverlayFrame();

            controller.expandFromAssist("gesture", null, false);
            drainOverlayFrame();
            assertTrue(controller.isSheetExpanded());
            assertFalse(controller.debugSheetWindowRoot().hasWindowFocus());
            android.widget.EditText empty = controller.debugSheetWindowRoot().findViewById(R.id.alpha_overlay_input);
            assertEquals(0, empty.length());
            var split = new OverlayFixtureBar(22_025);
            split.report(registry, true);
            drainOverlayFrame();
            assertTrue(AlphaContextRegistryService.splitSheetOwnsRestingDock());
            String report = assertSplitDockReport(controller, true);
            assertEquals("", AlphaContextRegistryService.currentForegroundRegisteredPackage());
            assertFalse(report, controller.isSheetExpanded());

            controller.expandFromAssist("gesture", null, false);
            drainOverlayFrame();
            assertFalse(controller.isSheetExpanded());
            assertFalse(controller.hasPendingExpand());
            assertFalse(controller.isTurnInFlight());
            assertFalse(controller.chatClientForTest().isVoiceActivityActive());
            split.report(registry, false);
            drainOverlayFrame();
            assertSplitDockReport(controller, false);
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            controller.expandFromAssist("gesture", null, false);
            drainOverlayFrame();
            assertTrue(controller.isSheetExpanded());

            var sheet = controller.debugSheetWindowRoot();
            Object host = ReflectionHelpers.callInstanceMethod(sheet, "getViewRootImpl");
            org.robolectric.shadows.ShadowViewRootImpl window = org.robolectric.shadow.api.Shadow.extract(host);
            window.callWindowFocusChanged(true);
            drainOverlayFrame();
            assertTrue(sheet.hasWindowFocus());
            window.callWindowFocusChanged(false);
            drainOverlayFrame();
            assertFalse(sheet.hasWindowFocus());
            var laterSplit = new OverlayFixtureBar(22_025);
            laterSplit.report(registry, true);
            drainOverlayFrame();
            assertTrue(AlphaContextRegistryService.splitSheetOwnsRestingDock());
            assertTrue(controller.isSheetExpanded());
            laterSplit.report(registry, false);
            controller.collapseToPill();
            drainOverlayFrame();

            controller.expandFromAssist("gesture", null, false);
            drainOverlayFrame();
            assertTrue(controller.isSheetExpanded());
            assertFalse(controller.debugSheetWindowRoot().hasWindowFocus());
            android.widget.EditText input = controller.debugSheetWindowRoot().findViewById(R.id.alpha_overlay_input);
            input.setText("Unsent while opening");
            var finalSplit = new OverlayFixtureBar(22_025);
            finalSplit.report(registry, true);
            drainOverlayFrame();
            assertTrue(AlphaContextRegistryService.splitSheetOwnsRestingDock());
            assertTrue(controller.isSheetExpanded());
            assertEquals("Unsent while opening", input.getText().toString());
            input.setText("");
            finalSplit.report(registry, false);
            drainOverlayFrame();
        } finally {
            ShadowBinder.reset();
            controller.collapseToPill();
            controller.detachFallbackService(app);
            registryHost.destroy();
            drainOverlayFrame();
            ReflectionHelpers.setStaticField(AlphaFloatingOverlayController.class, "instance", previous);
            AlphaAccessibilityService.setOverlayLifecycleListener(previous);
            AlphaUiControlExecutor.setOverlayBridge(previous);
            controller.chatClientForTest().close();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void signedSplitComposerHidesOnlyTheRestingAccessibilityPill() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var users = Shadows.shadowOf(app.getSystemService(android.os.UserManager.class));
        users.setUserForeground(true);
        users.setUserUnlocked(true);
        assertTrue(AlphaIpcContract.isInteractiveAndUnlocked(app));
        var registryHost = Robolectric.buildService(AlphaContextRegistryService.class).create();
        var accessibility = Robolectric.buildService(AlphaAccessibilityService.class).create();
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        var controller = AlphaFloatingOverlayController.shared(app);
        try {
            var registry = IAlphaContextRegistry.Stub.asInterface(registryHost.get().onBind(new Intent()));
            var packages = Shadows.shadowOf(app.getPackageManager());
            var signer = new Signature("01");
            useOverlayFixtureSigner(packages.getInternalMutablePackageInfo(app.getPackageName()), signer);
            String pkg = AlphaIpcContract.OS_OVERLAY_PACKAGE;
            installOverlayFixtureCaller(pkg, signer, 22_025);
            AlphaAccessibilityService.setOverlayLifecycleListener(controller);
            ReflectionHelpers.callInstanceMethod(accessibility.get(), "onServiceConnected");
            drainOverlayFrame();
            assertEquals(accessibility.get(), ReflectionHelpers.getField(controller, "accessibilityHost"));
            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            drainOverlayFrame();
            int type = ReflectionHelpers.getField(controller, "activeWindowType");
            assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, type);
            assertTrue(controller.isRootVisible());

            assertTrue(AlphaControlPolicy.isBlockedTarget(pkg, pkg + ".AlphaAssistSheetActivity"));
            packages.setPackagesForUid(22_025, pkg, "other.test");
            new OverlayFixtureBar(22_025).report(registry, true);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());
            assertSplitDockReport(controller, false);
            packages.setPackagesForUid(22_025, pkg);
            var visit = new OverlayFixtureBar(22_025);
            visit.report(registry, true);
            drainOverlayFrame();
            assertTrue(AlphaContextRegistryService.splitSheetOwnsRestingDock());
            assertSplitDockReport(controller, true);
            assertFalse(AlphaContextRegistryService.hasForegroundAppBarOwner());
            assertEquals("", AlphaContextRegistryService.currentForegroundRegisteredPackage());
            assertFalse(controller.isAssistantForegroundHidden());
            assertFalse(controller.isSensitiveHidden());
            assertFalse(controller.isRootVisible());
            assertTrue((controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);

            controller.expandFromAssist("gesture", "", false);
            drainOverlayFrame();
            assertTrue(controller.isSheetExpanded() && controller.isRootVisible());
            controller.collapseToPill();
            drainOverlayFrame();
            assertFalse(controller.isRootVisible());
            controller.onVoicePlaybackState(true);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());
            controller.onVoicePlaybackState(false);
            drainOverlayFrame();
            assertFalse(controller.isRootVisible());

            var newer = new OverlayFixtureBar(22_025);
            newer.report(registry, true);
            visit.report(registry, false);
            drainOverlayFrame();
            assertFalse(controller.isRootVisible());
            assertSplitDockReport(controller, true);
            newer.report(registry, false);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());
            assertSplitDockReport(controller, false);
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        } finally {
            ShadowBinder.reset();
            registryHost.destroy();
            accessibility.destroy();
            drainOverlayFrame();
            ShadowChoreographer.reset();
        }
    }

    // spec/app/shell/index.md, "Standalone Camera keeps the resting dock off its controls"
    @Test
    public void signedCameraHidesOnlyTheRestingDockWithoutAccessibility() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var registryHost = Robolectric.buildService(AlphaContextRegistryService.class).create();
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        var controller = AlphaFloatingOverlayController.shared(app);
        try {
            var registry = IAlphaContextRegistry.Stub.asInterface(registryHost.get().onBind(new Intent()));
            var packages = Shadows.shadowOf(app.getPackageManager());
            var signer = new Signature("01");
            useOverlayFixtureSigner(packages.getInternalMutablePackageInfo(app.getPackageName()), signer);
            String camera = AlphaIpcContract.NATIVE_CAMERA_PACKAGE;
            installOverlayFixtureCaller(camera, signer, 22_020);
            String webCamera = AlphaCameraCaptureHandoff.CAMERA_PACKAGE;
            installOverlayFixtureCaller(webCamera, signer, 22_021);
            installOverlayFixtureCaller("ai.alphacompute.notes", signer, 22_022);
            controller.onAccessibilityDisconnected();
            controller.attachFallbackService(app);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());

            new OverlayFixtureBar(22_022).report(registry, true);
            packages.setPackagesForUid(22_021, webCamera, "other.test");
            new OverlayFixtureBar(22_021).report(registry, true);
            packages.setPackagesForUid(22_020, camera, "other.test");
            new OverlayFixtureBar(22_020).report(registry, true);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());
            packages.setPackagesForUid(22_021, webCamera);
            var webVisit = new OverlayFixtureBar(22_021);
            webVisit.report(registry, true);
            drainOverlayFrame();
            assertTrue(AlphaContextRegistryService.cameraOwnsRestingDock());
            assertFalse(AlphaContextRegistryService.hasForegroundAppBarOwner());
            assertFalse(AlphaContextRegistryService.hasSignedForegroundVisit());
            assertFalse(controller.isRootVisible());
            assertTrue((controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);
            controller.expandFromAssist("widget", "Check timer", false);
            drainOverlayFrame();
            assertTrue(controller.isSheetExpanded() && controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
            controller.collapseToPill();
            drainOverlayFrame();
            assertFalse(controller.isRootVisible());
            webVisit.report(registry, false);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());
            packages.setPackagesForUid(22_020, camera);
            var visit = new OverlayFixtureBar(22_020);
            visit.report(registry, true);
            drainOverlayFrame();
            assertTrue(AlphaContextRegistryService.cameraOwnsRestingDock());
            assertEquals("", AlphaContextRegistryService.currentForegroundAppBarOwnerPackage());
            assertFalse(AlphaContextRegistryService.hasForegroundAppBarOwner());
            assertFalse(controller.isSensitiveHidden());
            assertFalse(controller.isRootVisible());
            assertTrue((controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);

            controller.expandFromAssist("widget", "Check status", false);
            drainOverlayFrame();
            assertTrue(controller.isSheetExpanded() && controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
            controller.collapseToPill();
            drainOverlayFrame();
            assertFalse(controller.isRootVisible());
            controller.onVoicePlaybackState(true);
            drainOverlayFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.VOICE_ACTIVE, controller.currentMode());
            assertTrue(controller.isRootVisible());
            controller.onVoicePlaybackState(false);
            drainOverlayFrame();
            assertFalse(controller.isRootVisible());
            controller.onControlState(true, camera, "Camera", 1, 2);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());
            controller.onControlState(false, "", "", 0, 0);
            drainOverlayFrame();
            assertFalse(controller.isRootVisible());

            var newer = new OverlayFixtureBar(22_020);
            newer.report(registry, true);
            visit.report(registry, false);
            drainOverlayFrame();
            assertFalse(controller.isRootVisible());
            Shadows.shadowOf(newer.token()).getDeathRecipients().forEach(IBinder.DeathRecipient::binderDied);
            visit.report(registry, true);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());

            var returning = new OverlayFixtureBar(22_020);
            returning.report(registry, true);
            controller.onForegroundWindowChanged(camera, "CameraActivity", false, false);
            drainOverlayFrame();
            controller.onAccessibilityDisconnected();
            drainOverlayFrame();
            assertFalse(controller.isRootVisible());
            returning.report(registry, false);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        } finally {
            ShadowBinder.reset();
            registryHost.destroy();
            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            controller.detachFallbackService(app);
            drainOverlayFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    private static final class BrowserSource extends IAlphaBrowserPageSource.Stub {
        IBinder.DeathRecipient death;
        int unlinks;

        @Override public void readPage(String owner, long epoch, String tab, String revision, String url,
            IAlphaBrowserPageReply reply) {}

        final AtomicInteger commits = new AtomicInteger();
        volatile boolean signed = true;
        volatile boolean validReceipt = true;

        @Override public void bindTabs(String owner, long epoch, long deadlineMs, String ticket, String tab,
            String revision, IAlphaActionCallback reply) throws android.os.RemoteException {
            if (owner.equals("a".repeat(64)) && epoch == 7 && "tab1".equals(tab) && "3".equals(revision)) {
                answer(ticket, "ready", reply);
            }
        }

        @Override public void changeTab(long deadlineMs, String ticket, String operation, String target,
            boolean privateTab, boolean commit, IAlphaActionCallback reply) throws android.os.RemoteException {
            if (commit) commits.incrementAndGet();
            answer(ticket, !commit ? "ready" : validReceipt ? operation : "wrong-action", reply);
        }

        @Override public void controlPage(String owner, long epoch, long deadlineMs, String ticket, String tabId,
            String revision, String commandJson, IAlphaActionCallback reply) throws android.os.RemoteException {}

        private void answer(String ticket, String action, IAlphaActionCallback reply) throws android.os.RemoteException {
            ShadowBinder.setCallingUid(signed ? 22009 : 22010);
            reply.onResult(ticket, true, action, null);
        }

        @Override public void linkToDeath(IBinder.DeathRecipient recipient, int flags) {
            death = recipient;
        }

        @Override public boolean unlinkToDeath(IBinder.DeathRecipient recipient, int flags) {
            if (death != recipient) return false;
            unlinks++;
            return true;
        }
    }

    private AlphaHeadlessDeviceActionClient.BoundAction tabVisit() throws Exception {
        var result = new FutureTask<AlphaHeadlessDeviceActionClient.BoundAction>(() -> {
            var screen = AlphaOverlayChatClient.applyActiveContext(null, AlphaContextRegistryService.currentActiveContextJson());
            var session = new AlphaAgentService.Session(7L, "a".repeat(64));
            var visit = AlphaBrowserTabs.bind(app, session, () -> true, screen, AlphaFilesReply.Mode.TYPED, "Switch to example");
            return visit == null ? null : visit.bind().apply(new AlphaHeadlessDeviceActionClient.BrowserSwitchTab("example"));
        });
        new Thread(result).start();
        return result.get(5, TimeUnit.SECONDS);
    }

    private IAlphaContextRegistry signedBrowserRegistry(AlphaContextRegistryService service) {
        var packages = Shadows.shadowOf(app.getPackageManager());
        var signer = new Signature("01");
        useOverlayFixtureSigner(packages.getInternalMutablePackageInfo(app.getPackageName()), signer);
        installOverlayFixtureCaller(AlphaIpcContract.NATIVE_BROWSER_PACKAGE, signer, 22009);
        ShadowBinder.setCallingUid(22009);
        return IAlphaContextRegistry.Stub.asInterface(service.onBind(new Intent()));
    }

    // spec/app/browser/reading.md, "Story: Ask Alpha about the page"
    // spec/app/assistant/context.md, "Story: Let my agent read the page I have open in Browser"
    @Test public void newBrowserChatsResumeOnlyTheSameLivePageAndQueuedChatsNeverRetarget() throws Exception {
        var registryHost = Robolectric.buildService(AlphaContextRegistryService.class).create();
        try {
            var registry = signedBrowserRegistry(registryHost.get());
            var source = new BrowserSource();
            long mark = SystemClock.elapsedRealtimeNanos();
            assertTrue(registry.registerBrowserVisit(source, mark - 1));
            String route = "/browser/tab/tab1";
            String page = new JSONObject().put("screen", "page").put("focusedEntityId", "tab1")
                .put("browserPage", new JSONObject().put("tabId", "tab1").put("revision", "3")
                    .put("url", "https://example.org/").put("title", "Example").put("capturedAt", 1)).toString();
            for (String scenario : List.of("returned", "queued", "hidden", "openedHidden", "owner", "samePublicationOwner",
                "consent", "expired", "otherTab", "revision", "stamp", "title", "url", "replacement")) {
                var requests = new CopyOnWriteArrayList<JSONObject>();
                var channel = AlphaOverlayChatClientReadinessAndOwnedScreenTest.newTestChannel("Answer", requests);
                assertTrue(channel.open(1L, "browser", Path.of("/tmp/browser-chat.sock")));
                var owner = new AtomicReference<>(new AlphaAgentService.Session(1L, "owner"));
                var listener = new RecordingListener();
                try (var client = new AlphaOverlayChatClient(app, listener, null, null, null, owner::get)) {
                    client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 3_000L, 30L);
                    assertTrue(registry.publishBrowserContext(source, route, page, false, 30_000L));
                    var opening = client.captureUnderlyingScreen(true);
                    if (!scenario.equals("samePublicationOwner")) {
                        assertTrue(registry.publishBrowserContext(source, "/browser/sensitive", "{}", true, 1_000L));
                    }
                    switch (scenario) {
                        case "openedHidden" -> opening = client.captureUnderlyingScreen(true);
                        case "owner", "samePublicationOwner" -> owner.set(new AlphaAgentService.Session(1L, "other"));
                        case "consent" -> assertTrue(registry.clearBrowserContext(source, false));
                        case "expired" -> {
                            long expiredAt = System.currentTimeMillis() - 1L;
                            var expired = AlphaOverlayChatClientReadinessAndOwnedScreenTest.browserContext(
                                "/browser/sensitive", "{}", true, expiredAt - 1_000L, expiredAt);
                            ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", expired);
                        }
                        case "otherTab" -> {
                            assertTrue(registry.publishBrowserContext(source, "/browser/tab/tab2", page.replace("tab1", "tab2"), false, 30_000L));
                            assertTrue(registry.publishBrowserContext(source, "/browser/sensitive", "{}", true, 30_000L));
                        }
                        case "replacement" -> {
                            source = new BrowserSource();
                            assertTrue(registry.registerBrowserVisit(source, mark));
                        }
                    }
                    String returned = switch (scenario) {
                        case "revision" -> page.replace("\"3\"", "\"4\"");
                        case "stamp" -> page.replace("\"capturedAt\":1", "\"capturedAt\":2");
                        case "title" -> page.replace("Example", "Changed");
                        case "url" -> page.replace("example.org", "example.net");
                        default -> page;
                    };
                    if (!scenario.equals("hidden")) assertTrue(registry.publishBrowserContext(source, route, returned, false, 30_000L));
                    var fresh = new JSONObject(returned);
                    fresh.getJSONObject("browserPage").put("text", "Fresh article");
                    client.setPageReaderForTest(screen -> AlphaOverlayChatClient.mergeFreshBrowserPage(screen, fresh.toString()));
                    var release = new CountDownLatch(1);
                    ExecutorService worker = ReflectionHelpers.getField(client, "worker");
                    worker.submit(() -> release.await(5, TimeUnit.SECONDS));
                    try {
                        client.sendPrompt("What about July?", opening, true, false, null, null, () -> true, null);
                        if (scenario.equals("queued")) {
                            assertTrue(registry.publishBrowserContext(source, "/browser/sensitive", "{}", true, 30_000L));
                            assertTrue(registry.publishBrowserContext(source, route, page, false, 30_000L));
                        }
                    } finally {
                        release.countDown();
                    }
                    assertTrue(scenario, listener.assistantSettled.await(5, TimeUnit.SECONDS));
                    assertEquals(scenario, 1, requests.size());
                    var metadata = requests.get(0).optJSONObject("metadata");
                    if (scenario.equals("returned")) {
                        assertEquals("Fresh article", metadata.getJSONObject("browserPage").getString("text"));
                    } else {
                        assertFalse(scenario, metadata != null && metadata.has("browserPage"));
                    }
                } finally {
                    channel.retire(1L);
                }
            }
        } finally {
            ShadowBinder.reset();
            registryHost.destroy();
        }
    }

    // spec/app/browser/index.md, "Story: Let the agent open a page"
    @Test public void browserTabActionsRequireTheRegisteredSignedSourceAndAnExactReceipt() throws Exception {
        var registryHost = Robolectric.buildService(AlphaContextRegistryService.class).create();
        try {
            var registry = signedBrowserRegistry(registryHost.get());
            var source = new BrowserSource();
            long mark = SystemClock.elapsedRealtimeNanos();
            String page = new JSONObject().put("screen", "page").put("focusedEntityId", "tab1")
                .put("browserPage", new JSONObject().put("tabId", "tab1").put("revision", "3")
                    .put("url", "https://example.org/").put("title", "Example").put("capturedAt", 1)).toString();
            assertTrue(registry.registerBrowserVisit(source, mark - 1));
            assertTrue(registry.publishBrowserContext(source, "/browser", page, false, 30_000L));
            source.signed = false;
            assertNull(tabVisit());
            source.signed = true;
            var action = tabVisit();
            assertNotNull(action);
            var checked = new FutureTask<>(() -> action.current() && action.execute() == AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED
                && action.execute() == AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE);
            new Thread(checked).start();
            assertTrue(checked.get(5, TimeUnit.SECONDS));
            assertEquals(1, source.commits.get());
            source.validReceipt = false;
            var uncertain = tabVisit();
            var lost = new FutureTask<>(uncertain::execute);
            new Thread(lost).start();
            assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN, lost.get(5, TimeUnit.SECONDS));
            var stale = tabVisit();
            ShadowBinder.setCallingUid(22009);
            assertTrue(registry.registerBrowserVisit(new BrowserSource(), mark));
            var revoked = new FutureTask<>(stale::execute);
            new Thread(revoked).start();
            assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE, revoked.get(5, TimeUnit.SECONDS));
            assertEquals(2, source.commits.get());
        } finally {
            ShadowBinder.reset();
            registryHost.destroy();
        }
    }

    @Test public void browserActivityReplacementRejectsStalePublicationClearReadAndDeath() throws Exception {
        var registryHost = Robolectric.buildService(AlphaContextRegistryService.class).create();
        try {
            var registry = signedBrowserRegistry(registryHost.get());
            var older = new BrowserSource();
            var newer = new BrowserSource();
            long mark = SystemClock.elapsedRealtimeNanos();
            assertFalse(registry.registerBrowserVisit(older, 0));
            assertFalse(registry.registerBrowserVisit(older, mark + 10_000_000_000L));
            assertTrue(registry.registerBrowserVisit(older, mark - 1));
            assertTrue(registry.publishBrowserContext(older, "old", "{}", false, 30_000L));
            assertEquals(older, AlphaContextRegistryService.currentBrowserSource());
            assertFalse(registry.registerBrowserVisit(newer, mark - 1));
            assertTrue(registry.registerBrowserVisit(newer, mark));
            assertNull(AlphaContextRegistryService.currentActiveContextJson());
            assertNull(AlphaContextRegistryService.currentBrowserSource());
            assertEquals(1, older.unlinks);
            assertTrue(registry.publishBrowserContext(newer, "new", "{}", false, 30_000L));
            long publication = new JSONObject(AlphaContextRegistryService.currentActiveContextJson())
                .getLong("browserPublication");
            assertTrue(registry.registerBrowserVisit(newer, mark));
            assertTrue(registry.publishBrowserContext(newer, "new", "{}", false, 60_000L));
            assertEquals(publication, new JSONObject(AlphaContextRegistryService.currentActiveContextJson())
                .getLong("browserPublication"));
            assertFalse(registry.registerBrowserVisit(older, mark - 1));
            assertFalse(registry.publishBrowserContext(older, "late", "{}", false, 30_000L));
            assertFalse(registry.clearBrowserContext(older, true));
            registry.clearContext("browser");
            registry.publishContext("browser", "unscoped", "{}", false, 30_000L);
            older.death.binderDied();
            assertEquals(newer, AlphaContextRegistryService.currentBrowserSource());
            assertEquals("new", new JSONObject(AlphaContextRegistryService.currentActiveContextJson()).getString("route"));
            assertTrue(registry.clearBrowserContext(newer, false));
            assertNull(AlphaContextRegistryService.currentBrowserSource());
            assertTrue(registry.publishBrowserContext(newer, "new", "{}", false, 30_000L));
            assertTrue(new JSONObject(AlphaContextRegistryService.currentActiveContextJson())
                .getLong("browserPublication") > publication);
            assertTrue(registry.publishBrowserContext(newer, "private", "{}", true, 30_000L));
            assertNull(AlphaContextRegistryService.currentBrowserSource());
            assertTrue(registry.publishBrowserContext(newer, "checked", "{}", false, 30_000L));
            newer.death.binderDied();
            assertNull(AlphaContextRegistryService.currentActiveContextJson());
            assertEquals("", AlphaContextRegistryService.currentForegroundRegisteredPackage());
            assertFalse(registry.registerBrowserVisit(newer, mark));
            assertFalse(registry.publishBrowserContext(newer, "late", "{}", false, 30_000L));
            assertEquals(1, newer.unlinks);
        } finally {
            ShadowBinder.reset();
            registryHost.destroy();
        }
    }

    private static final class FakeFilesActionSource extends IAlphaFilesActionSource.Stub {
        final AtomicInteger binds = new AtomicInteger();
        volatile boolean acceptBind = true;

        @Override public void prepare(String ownerScope, long epoch, long deadlineMs, String ticket,
            String parent, String name, int shown, IAlphaActionCallback reply) {}

        @Override public void verify(String ownerScope, long epoch, long deadlineMs, String ticket,
            IAlphaActionCallback reply) {}

        @Override public void commit(String ownerScope, long epoch, long deadlineMs, String ticket,
            IAlphaActionCallback reply) {}

        @Override public void bindFrame(String ownerScope, long epoch, long deadlineMs, String visit,
            IAlphaActionCallback reply) throws RemoteException {
            binds.incrementAndGet();
            if (acceptBind) {
                reply.onResult(visit, true, "{\"view\":\"files\",\"action\":\"ready\"}", null);
            } else {
                reply.onResult(visit, false, null, "NotReady");
            }
        }

        @Override public void prepareBound(String ownerScope, long epoch, long deadlineMs, String ticket,
            String visit, String path, int shown, String filterUri, IAlphaActionCallback reply) {}
    }

    // spec/app/files/index.md, "An explicit request to open or filter Files may act directly on the same idle Files view"
    @Test public void directFilesTurnUsesSignedFilesVisitWithAccessibilityOffAndFailsClosedOtherwise() throws Exception {
        var registryHost = Robolectric.buildService(AlphaContextRegistryService.class).create();
        try {
            var registry = IAlphaContextRegistry.Stub.asInterface(registryHost.get().onBind(new Intent()));
            var packages = Shadows.shadowOf(app.getPackageManager());
            var signer = new Signature("01");
            useOverlayFixtureSigner(packages.getInternalMutablePackageInfo(app.getPackageName()), signer);
            final String filesPkg = "ai.alphacompute.native.files";
            installOverlayFixtureCaller(filesPkg, signer, 22019);
            ShadowBinder.setCallingUid(22019);
            var source = new FakeFilesActionSource();
            long mark = SystemClock.elapsedRealtimeNanos();
            String listing = new JSONObject()
                .put("screen", "browse")
                .put("meta", new JSONObject().put("section", "browse"))
                .toString();
            assertTrue(registry.publishForegroundContext(source, mark - 10, "files", "/files/browse", listing, false, 30_000L));
            assertNotNull(AlphaContextRegistryService.currentFilesSource());

            // Accessibility is OFF: applyActiveContext keeps owned Files metadata withheld from ScreenSnapshot.
            var captured = AlphaOverlayChatClient.applyActiveContext(
                new AlphaOverlayChatClient.ScreenSnapshot("", "", null, false, false, "", 0),
                AlphaContextRegistryService.currentActiveContextJson()
            );
            assertEquals("", captured.packageName);
            assertFalse(captured.canShare());

            var session = new AlphaAgentService.Session(7L, "a".repeat(64));
            var askFirst = new AtomicBoolean(false);
            var sheetLive = new AtomicBoolean(true);
            var listener = new AlphaOverlayChatClient.Listener() {
                @Override public void onAssistantDelta(String accumulatedText) {}
                @Override public void onAssistantDone(String finalText, boolean spoken) {}
                @Override public void onAssistantError(String message) {}
                @Override public void onVoiceState(boolean listening, String statusText) {}
                @Override public void onLeaseRequested(String packageName, String appLabel) {}
                @Override public void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps) {}
                @Override public java.util.function.BooleanSupplier filesDirectVisit() { return sheetLive::get; }
            };
            try (var client = new AlphaOverlayChatClient(app, listener, null, null, null, () -> session)) {
                client.setAskBeforeActingSupplierForTest(askFirst::get);
                java.util.Map<String, Object> headers = java.util.Map.of(
                    AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES,
                    AlphaHeadlessDeviceActionClient.CAP_FILES_BROWSER_V1
                );
                java.util.concurrent.Callable<AlphaOverlayChatClient.StreamedReply> runConfigure = () -> {
                    var reply = new AlphaOverlayChatClient.StreamedReply("Open alpha_qa_demo.txt in Files");
                    var metadata = new JSONObject().put("voiceUi", new JSONObject()
                        .put("viewDelivery", "completed-action")
                        .put("uiClientId", "alpha-headless-files"));
                    client.configureDeviceTurn(reply, metadata, headers, captured, () -> false, false, false, true);
                    reply.words.append(metadata.getJSONObject("voiceUi").optString("agentActionMode", ""));
                    return reply;
                };
                var task = new FutureTask<>(runConfigure);
                new Thread(task).start();
                var reply = task.get(5, TimeUnit.SECONDS);
                assertEquals(AlphaFilesReply.Mode.TYPED, reply.filesMode);
                assertEquals("direct-files-v1", reply.words.toString());
                assertNotNull(reply.filesFrame);
                assertTrue(reply.filesSource.getAsBoolean());
                assertEquals(1, source.binds.get());

                // Closing/hiding the overlay sheet revokes directSource authority immediately.
                sheetLive.set(false);
                assertFalse(reply.filesSource.getAsBoolean());
                sheetLive.set(true);
                assertTrue(reply.filesSource.getAsBoolean());

                // Replacing the signed Files visit immediately revokes directSource authority.
                ShadowBinder.setCallingUid(22019);
                var replacement = new FakeFilesActionSource();
                assertTrue(registry.publishForegroundContext(replacement, mark - 5, "files", "/files/browse", listing, false, 30_000L));
                assertFalse(reply.filesSource.getAsBoolean());

                // Ask before Alpha acts = ON keeps Mode.REVIEW and never binds a direct frame.
                askFirst.set(true);
                var askTask = new FutureTask<>(runConfigure);
                new Thread(askTask).start();
                var reviewed = askTask.get(5, TimeUnit.SECONDS);
                assertEquals(AlphaFilesReply.Mode.REVIEW, reviewed.filesMode);
                assertEquals("", reviewed.words.toString());
                assertNull(reviewed.filesFrame);
                askFirst.set(false);

                // A conflicting non-Files foreground snapshot (e.g. Accessibility sees another app) must fail closed.
                var bank = new AlphaOverlayChatClient.ScreenSnapshot("com.example.bank", "Bank", null, false, false, "", 0);
                var bankTask = new FutureTask<AlphaOverlayChatClient.StreamedReply>(() -> {
                    var r = new AlphaOverlayChatClient.StreamedReply("Open alpha_qa_demo.txt in Files");
                    var m = new JSONObject().put("voiceUi", new JSONObject()
                        .put("viewDelivery", "completed-action")
                        .put("uiClientId", "alpha-headless-files"));
                    client.configureDeviceTurn(r, m, headers, bank, () -> true, false, false, true);
                    r.words.append(m.getJSONObject("voiceUi").optString("agentActionMode", ""));
                    return r;
                });
                new Thread(bankTask).start();
                var bankReply = bankTask.get(5, TimeUnit.SECONDS);
                assertEquals(AlphaFilesReply.Mode.REVIEW, bankReply.filesMode);
                assertEquals("", bankReply.words.toString());
                assertNull(bankReply.filesFrame);
                assertFalse(bankReply.filesSource.getAsBoolean());

                // Marking Files context sensitive revokes direct authority.
                ShadowBinder.setCallingUid(22019);
                assertTrue(registry.publishForegroundContext(replacement, mark - 5, "files", "/files/protected", "{}", true, 30_000L));
                var sensitiveTask = new FutureTask<>(runConfigure);
                new Thread(sensitiveTask).start();
                var sensitiveReply = sensitiveTask.get(5, TimeUnit.SECONDS);
                assertEquals(AlphaFilesReply.Mode.REVIEW, sensitiveReply.filesMode);
                assertEquals("", sensitiveReply.words.toString());
                assertNull(sensitiveReply.filesFrame);
                assertFalse(sensitiveReply.filesSource.getAsBoolean());
            }
        } finally {
            ShadowBinder.reset();
            registryHost.destroy();
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void topVisitsOrderDifferentProcessesAndRejectOldDeathsClearsAndReplies() throws Exception {
        var registryHost = Robolectric.buildService(AlphaContextRegistryService.class).create();
        try {
            var registry = IAlphaContextRegistry.Stub.asInterface(registryHost.get().onBind(new Intent()));
            var packages = Shadows.shadowOf(app.getPackageManager());
            var signer = new Signature("01");
            useOverlayFixtureSigner(packages.getInternalMutablePackageInfo(app.getPackageName()), signer);
            var notes = "ai.alphacompute.native.notes";
            var clock = "ai.alphacompute.native.clock";
            installOverlayFixtureCaller(notes, signer, 22011);
            installOverlayFixtureCaller(clock, signer, 22012);
            installOverlayFixtureCaller(AlphaIpcContract.NATIVE_BROWSER_PACKAGE, signer, 22009);
            long now = SystemClock.elapsedRealtimeNanos();
            var left = new Binder();
            var right = new Binder();
            var browser = new BrowserSource();
            ShadowBinder.setCallingUid(22011);
            assertFalse(registry.publishForegroundContext(null, now, "notes", "invalid", "{}", false, 30_000L));
            assertFalse(registry.publishForegroundContext(left, 0L, "notes", "invalid", "{}", false, 30_000L));
            assertFalse(registry.publishForegroundContext(left, now + 10_000_000_000L, "notes", "future", "{}", false, 30_000L));
            assertTrue(registry.publishForegroundContext(left, now - 4, "notes", "first", "{}", false, 30_000L));
            var staleDeath = Shadows.shadowOf(left).getDeathRecipients().iterator().next();
            ShadowBinder.setCallingUid(22012);
            assertFalse(registry.publishForegroundContext(right, now - 4, "clock", "tie", "{}", false, 30_000L));
            assertTrue(registry.publishForegroundContext(right, now - 3, "clock", "timer", "{}", false, 30_000L));
            assertFalse(registry.clearForegroundContext(left, now - 3, true));
            registry.clearContext("clock");
            ShadowBinder.setCallingUid(22011);
            assertFalse(registry.publishForegroundContext(left, now - 4, "notes", "late", "{}", false, 30_000L));
            assertFalse(registry.clearForegroundContext(left, now - 4, true));
            assertEquals(clock, AlphaContextRegistryService.currentActiveContextPackage());
            ShadowBinder.setCallingUid(22009);
            assertFalse(registry.registerBrowserVisit(browser, now - 4));
            assertFalse(registry.publishForegroundContext(browser, now, "browser", "unscoped", "{}", false, 30_000L));
            assertTrue(registry.registerBrowserVisit(browser, now - 2));
            assertNull(AlphaContextRegistryService.currentActiveContextJson());
            assertEquals("", AlphaContextRegistryService.currentForegroundRegisteredPackage());
            assertTrue(registry.publishBrowserContext(browser, "page", "{}", false, 30_000L));
            ShadowBinder.setCallingUid(22012);
            assertFalse(registry.publishForegroundContext(right, now - 3, "clock", "late", "{}", false, 30_000L));
            assertEquals(browser, AlphaContextRegistryService.currentBrowserSource());
            ShadowBinder.setCallingUid(22011);
            assertTrue(registry.publishForegroundContext(left, now - 1, "notes", "returned", "{}", false, 30_000L));
            assertFalse(registry.clearForegroundContext(left, now - 4, true));
            staleDeath.binderDied();
            ShadowBinder.setCallingUid(22009);
            assertFalse(registry.clearBrowserContext(browser, true));
            assertFalse(registry.publishBrowserContext(browser, "late", "{}", false, 30_000L));
            browser.death.binderDied();
            assertEquals(notes, AlphaContextRegistryService.currentActiveContextPackage());
            ShadowBinder.setCallingUid(22011);
            assertTrue(registry.clearForegroundContext(left, now - 1, false));
            assertNull(AlphaContextRegistryService.currentActiveContextJson());
            assertTrue(registry.publishForegroundContext(left, now - 1, "notes", "ready", "{}", false, 30_000L));
            assertTrue(registry.clearForegroundContext(left, now - 1, true));
            assertFalse(registry.publishForegroundContext(left, now - 1, "notes", "released", "{}", false, 30_000L));
            assertTrue(registry.publishForegroundContext(left, now, "notes", "new", "{}", false, 30_000L));
            Shadows.shadowOf(left).getDeathRecipients().iterator().next().binderDied();
            assertNull(AlphaContextRegistryService.currentActiveContextJson());
            assertFalse(registry.publishForegroundContext(left, now, "notes", "dead", "{}", false, 30_000L));
            registry.registerClient(right);
            registry.publishContext("notes", "unscoped", "{}", false, 30_000L);
            assertEquals(notes, AlphaContextRegistryService.currentActiveContextPackage());
            registry.clearContext("notes");
            assertNull(AlphaContextRegistryService.currentActiveContextJson());
        } finally {
            ShadowBinder.reset();
            registryHost.destroy();
        }
    }

    @Test public void lastClientDeathCannotEraseAReplacementPublishedBeforeCleanup() throws Exception {
        var registryHost = Robolectric.buildService(AlphaContextRegistryService.class).create();
        try {
            var registry = IAlphaContextRegistry.Stub.asInterface(registryHost.get().onBind(new Intent()));
            var packages = Shadows.shadowOf(app.getPackageManager());
            var signer = new Signature("01");
            useOverlayFixtureSigner(packages.getInternalMutablePackageInfo(app.getPackageName()), signer);
            var browser = AlphaIpcContract.NATIVE_BROWSER_PACKAGE;
            installOverlayFixtureCaller(browser, signer, 22009);
            ShadowBinder.setCallingUid(22009);
            var old = new BrowserSource();
            var replacement = new BrowserSource();
            registry.registerClient(old);
            registry.publishContext("browser", "old", "{}", false, 30_000L);
            var cleanup = new FutureTask<Void>(old.death::binderDied, null);
            var worker = new Thread(cleanup);
            Object lock = ReflectionHelpers.getStaticField(AlphaContextRegistryService.class, "STATE_LOCK");
            synchronized (lock) {
                worker.start();
                for (int i = 0; i < 1000 && worker.isAlive() && worker.getState() != Thread.State.BLOCKED; i++) {
                    worker.join(2);
                }
                assertEquals(Thread.State.BLOCKED, worker.getState());
                registry.registerClient(replacement);
                registry.publishContext("browser", "replacement", "{}", false, 30_000L);
            }
            cleanup.get(5, TimeUnit.SECONDS);
            assertEquals(1, old.unlinks);
            assertEquals(replacement, AlphaContextRegistryService.currentBrowserSource());
            assertEquals(browser, AlphaContextRegistryService.currentForegroundRegisteredPackage());
            assertEquals("replacement", new JSONObject(AlphaContextRegistryService.currentActiveContextJson()).getString("route"));
            registry.clearContext("browser");
            assertNull(AlphaContextRegistryService.currentActiveContextJson());
            registry.publishContext("browser", "again", "{}", false, 30_000L);
            replacement.death.binderDied();
            assertNull(AlphaContextRegistryService.currentActiveContextJson());
            assertEquals("", AlphaContextRegistryService.currentForegroundRegisteredPackage());
        } finally {
            ShadowBinder.reset();
            registryHost.destroy();
        }
    }

    @Test public void browserVisitRequiresOneSignedPackageAndNeverProbesRemoteDescriptorsOnMain() throws Exception {
        var registryHost = Robolectric.buildService(AlphaContextRegistryService.class).create();
        try {
            var registry = IAlphaContextRegistry.Stub.asInterface(registryHost.get().onBind(new Intent()));
            var packages = Shadows.shadowOf(app.getPackageManager());
            var signer = new Signature("01");
            useOverlayFixtureSigner(packages.getInternalMutablePackageInfo(app.getPackageName()), signer);
            var browser = AlphaIpcContract.NATIVE_BROWSER_PACKAGE;
            installOverlayFixtureCaller(browser, signer, 22009);
            ShadowBinder.setCallingUid(22009);
            registry.registerClient(new Binder() {
                @Override public String getInterfaceDescriptor() {
                    throw new AssertionError("Anonymous unscoped Binder queried on the main thread");
                }
            });
            registry.publishContext("browser", "unscoped", "{}", false, 30_000L);
            assertNull(AlphaContextRegistryService.currentBrowserSource());
            assertTrue(AlphaContextRegistryService.currentActiveContextJson().contains("unscoped"));
            registry.clearContext("browser");
            assertNull(AlphaContextRegistryService.currentActiveContextJson());
            var source = new BrowserSource();
            packages.setPackagesForUid(22009, browser, "other.test");
            long mark = SystemClock.elapsedRealtimeNanos();
            assertFalse(registry.registerBrowserVisit(source, mark));
            packages.setPackagesForUid(22009, browser);
            assertTrue(registry.registerBrowserVisit(source, mark));
            assertTrue(registry.publishBrowserContext(source, "checked", "{}", false, 30_000L));
            packages.setPackagesForUid(22009, browser, "other.test");
            assertFalse(registry.publishBrowserContext(source, "stale", "{}", false, 30_000L));
            assertFalse(registry.clearBrowserContext(source, true));
            packages.setPackagesForUid(22009, browser);
            assertTrue(registry.clearBrowserContext(source, true));
            assertNull(AlphaContextRegistryService.currentActiveContextJson());
            assertEquals(1, source.unlinks);
        } finally {
            ShadowBinder.reset();
            registryHost.destroy();
        }
    }

    private record OverlayFixtureBar(int uid, Binder token, long topSinceNanos) {
        OverlayFixtureBar(int uid) {
            this(uid, new Binder(), SystemClock.elapsedRealtimeNanos());
        }

        void report(IAlphaContextRegistry registry, boolean visible) throws RemoteException {
            ShadowBinder.setCallingUid(uid);
            try {
                registry.setForegroundAppBar(token, topSinceNanos, visible);
            } finally {
                ShadowBinder.reset();
            }
        }
    }

    private void installOverlayFixtureCaller(String name, Signature signer, int uid) {
        var installed = new PackageInfo();
        installed.packageName = name;
        installed.applicationInfo = new ApplicationInfo();
        installed.applicationInfo.packageName = name;
        installed.applicationInfo.uid = uid;
        useOverlayFixtureSigner(installed, signer);
        var packages = Shadows.shadowOf(app.getPackageManager());
        packages.installPackage(installed);
        packages.setPackagesForUid(uid, name);
    }

    @SuppressWarnings("deprecation")
    private static void useOverlayFixtureSigner(PackageInfo installed, Signature signature) {
        installed.signatures = new Signature[] {signature};
        installed.signingInfo = new SigningInfo();
        Shadows.shadowOf(installed.signingInfo).setSignatures(installed.signatures);
    }

    @Test
    public void floatingOverlayResolvePaletteRespectsAlphaThemeAndSystemDarkMode() {
        AlphaFloatingOverlayController.OverlayPalette tokyoNight =
            AlphaFloatingOverlayController.resolvePalette("tokyo-night", false);
        assertTrue(tokyoNight.isDark());
        assertEquals(0xFF1C2131, tokyoNight.surface());

        for (String darkTheme : List.of("ink-dark", "gruvbox", "catppuccin", "everforest")) {
            AlphaFloatingOverlayController.OverlayPalette palette =
                AlphaFloatingOverlayController.resolvePalette(darkTheme, false);
            assertTrue("Expected dark palette for " + darkTheme, palette.isDark());
        }

        AlphaFloatingOverlayController.OverlayPalette crispLight =
            AlphaFloatingOverlayController.resolvePalette("crisp-light", true);
        assertFalse(crispLight.isDark());
        assertEquals(0xFFFFFFFF, crispLight.surface());

        assertTrue(AlphaFloatingOverlayController.resolvePalette("material-you", true).isDark());
        assertFalse(AlphaFloatingOverlayController.resolvePalette("material-you", false).isDark());
        assertTrue(AlphaFloatingOverlayController.resolvePalette(null, true).isDark());
        assertFalse(AlphaFloatingOverlayController.resolvePalette(null, false).isDark());
    }

    @Test
    public void floatingOverlayCollapsesSheetOnSensitiveOrKeyguardAndMarksInvisibleWindowNotTouchable() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        KeyguardManager keyguard = app.getSystemService(KeyguardManager.class);
        ShadowKeyguardManager shadowKeyguard = Shadows.shadowOf(keyguard);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.attachFallbackService(app);
            drainOverlayFrame();

            controller.expandFromAssist("widget", "Check status", false);
            drainOverlayFrame();
            assertTrue(controller.isSheetExpanded());
            assertTrue(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

            controller.onForegroundWindowChanged("com.x8bit.bitwarden", "VaultActivity", false, false);
            drainOverlayFrame();
            assertFalse(controller.isSheetExpanded());
            assertFalse(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags());
            controller.expandFromAssist("widget", "Check status", false);
            drainOverlayFrame();
            assertFalse(controller.isSheetExpanded());
            assertFalse(controller.isRootVisible());

            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            drainOverlayFrame();
            controller.expandFromAssist("widget", "Check status", false);
            drainOverlayFrame();
            assertTrue(controller.isSheetExpanded());
            assertTrue(controller.isRootVisible());

            shadowKeyguard.setKeyguardLocked(true);
            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            drainOverlayFrame();
            assertFalse(controller.isSheetExpanded());
            assertFalse(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags());
            shadowKeyguard.setKeyguardLocked(false);

            controller.onControlStep("com.google.android.deskclock", "tap", true);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

            Rect pillBounds = controller.rootScreenBounds();
            controller.onDodgeCoordinates(pillBounds.centerX(), pillBounds.centerY(), 200L);
            drainOverlayFrame();
            assertFalse(controller.isRootVisible());
            assertTrue((controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);
            assertTrue((controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0);

            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(250));
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

            shadowKeyguard.setKeyguardLocked(true);
            controller.onForegroundWindowChanged("com.google.android.deskclock", "DeskClock", false, false);
            drainOverlayFrame();
            assertFalse(controller.isRootVisible());
            assertTrue((controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);
            assertTrue((controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0);

            shadowKeyguard.setKeyguardLocked(false);
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(1100));
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

            controller.onControlState(false, "", "", 0, 0);
            drainOverlayFrame();
            assertTrue(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        } finally {
            shadowKeyguard.setKeyguardLocked(false);
            controller.onControlState(false, "", "", 0, 0);
            controller.detachFallbackService(app);
            drainOverlayFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    private static void drainOverlayFrame() {
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
    }

    @Test
    public void floatingOverlayPendingExpandSurvivesMidAttachVisibilityRefresh() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.expandFromAssist("widget", "Check weather", false);
            drainOverlayFrame();
            assertTrue(controller.hasPendingExpand());

            controller.attachFallbackService(app);
            drainOverlayFrame();
            assertFalse(controller.hasPendingExpand());
            assertTrue(controller.isSheetExpanded());
            assertTrue(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);

            controller.collapseToPill();
            drainOverlayFrame();
            assertFalse(controller.isSheetExpanded());
            assertTrue(controller.isRootVisible());
            assertEquals(0, controller.currentWindowFlags() & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        } finally {
            controller.detachFallbackService(app);
            drainOverlayFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/voice/index.md, "The floating pill respects the sheet's draft and the active reading"
    @Test
    public void mutingOrRecordingRetiresAQueuedReadingBeforeSynthesis() throws Exception {
        for (String action : List.of("mute", "mute-again", "record")) {
            var calls = new CopyOnWriteArrayList<String>();
            try (var client = new AlphaOverlayChatClient(app, new RecordingListener(), (plugin, method, id, options, resolve, reject) -> {
                if (answerDeviceDecoder(method, resolve)) return true;
                switch (method) {
                    case "startRecording" -> resolve.accept(new JSONObject(java.util.Map.of("recordingId", "mic", "status", "recording")));
                    case "cancelRecording" -> resolve.accept(new JSONObject());
                    default -> calls.add(method);
                }
                return true;
            })) {
                if (!"mute".equals(action)) assertTrue(client.toggleSpeakerMuted());
                var queued = new FutureTask<>(() -> client.readMessageAloud("Read once"));
                new Thread(queued).start();
                assertTrue(queued.get(5, TimeUnit.SECONDS));
                assertFalse(client.isSpeakerMuted());
                if ("record".equals(action)) {
                    client.toggleVoiceInput(words -> {});
                    assertTrue(client.recorderStarted());
                    assertTrue(client.isSpeakerMuted());
                } else assertTrue(client.toggleSpeakerMuted());
                ShadowLooper.shadowMainLooper().idle();
                assertTrue(calls.isEmpty());
                if ("record".equals(action)) client.stopActiveVoiceSession();
                assertTrue(client.isSpeakerMuted());
                assertFalse(client.isVoiceActivityActive());
                assertFalse(client.speakText("Stay quiet"));
            }
        }
    }

    @Test
    public void stoppingOrMutingAnExplicitReadingNeverUnmutesTalk() throws Exception {
        for (String action : List.of("stop", "mute", "mute-before-play")) {
            var ticket = new AtomicReference<String>();
            var ready = new AtomicReference<Consumer<JSONObject>>();
            var calls = new ArrayList<String>();
            try (var client = new AlphaOverlayChatClient(app, new RecordingListener(), (plugin, method, id, options, resolve, reject) -> {
                calls.add(method);
                if ("synthesizeLocal".equals(method)) {
                    ticket.set(id);
                    ready.set(resolve);
                } else {
                    if (!"play".equals(method)) assertEquals(ticket.get(), options.optString("requestId"));
                    resolve.accept(new JSONObject());
                }
                return true;
            })) {
                assertTrue(client.toggleSpeakerMuted());
                assertTrue(client.readMessageAloud("A private reply"));
                assertFalse(client.isSpeakerMuted());
                assertFalse(client.speakText("Stay quiet"));
                var audio = new JSONObject().put("playbackId", "reading");
                boolean pending = "mute-before-play".equals(action);
                if (!pending) ready.get().accept(audio);
                if ("stop".equals(action)) client.stopSpeakingOnly();
                else assertTrue(client.toggleSpeakerMuted());
                if (pending) ready.get().accept(audio);
                assertEquals(action, pending ? List.of("synthesizeLocal", "cancel", "stopPlayback")
                    : List.of("synthesizeLocal", "play", "cancel", "stopPlayback"), calls);
                assertTrue(client.isSpeakerMuted());
                assertFalse(client.isVoiceActivityActive());
                assertFalse(client.speakText("Stay quiet"));
            }
        }
    }

    @Test
    public void finishedOrRejectedReadAloudNeverBlocksTheNextRecording() throws Exception {
        for (boolean muted : List.of(false, true)) readThenRecord(muted);
    }

    private void readThenRecord(boolean muted) throws Exception {
        for (String outcome : List.of("ended", "synthesis-error", "no-id", "play-refused", "rejected")) {
            var attempts = new AtomicInteger();
            var listener = new RecordingListener();
            try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
                if (answerDeviceDecoder(method, resolve)) return true;
                switch (method) {
                    case "synthesizeLocal" -> {
                        attempts.incrementAndGet();
                        if (outcome.equals("rejected")) return false;
                        if (outcome.equals("synthesis-error")) reject.accept("UNAVAILABLE", "No audio");
                        else if (outcome.equals("no-id")) resolve.accept(new JSONObject());
                        else resolve.accept(new JSONObject(java.util.Map.of("playbackId", "read-1")));
                    }
                    case "play" -> {
                        if (outcome.equals("play-refused")) return false;
                        resolve.accept(new JSONObject());
                    }
                    case "startRecording" -> resolve.accept(new JSONObject(java.util.Map.of("recordingId", "mic", "status", "recording")));
                    case "cancelRecording" -> resolve.accept(new JSONObject());
                    default -> throw new AssertionError(method);
                }
                return true;
            })) {
                if (muted) assertTrue(client.toggleSpeakerMuted());
                assertFalse(client.readMessageAloud(" "));
                assertEquals(muted, client.isSpeakerMuted());
                assertEquals(!outcome.equals("rejected"), client.readMessageAloud("An earlier reply"));
                if (outcome.equals("ended")) {
                    assertFalse(client.isSpeakerMuted());
                    client.handleSpeechEvent("playbackEnded", new JSONObject().put("playbackId", "read-1"), 0L);
                }
                assertFalse(client.isVoiceActivityActive());
                assertEquals(outcome, muted, client.isSpeakerMuted());
                if (muted) assertFalse(client.speakText("Stay quiet"));
                client.toggleVoiceInput(listener.transcripts::add);
                assertTrue(outcome, client.recorderStarted());
                assertFalse(client.readMessageAloud("Do not read into the microphone"));
                assertEquals(muted, client.isSpeakerMuted());
                assertEquals(1, attempts.get());
                client.stopActiveVoiceSession();
                assertTrue(listener.transcripts.isEmpty());
            }
        }
    }

    // spec/app/voice/index.md, "Story: Mute, interrupt and stop"; spec/app/voice/index.md, "Story: Hold a spoken conversation"
    @Test
    public void interruptOnTheSheetWaitsForPlaybackAndShowsOnlyTheCurrentUnsentWords() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        Shadows.shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
        var owner = new ai.alphacompute.alphaphone.AlphaAgentService.Session(1L, "fixture");
        var overlay = new AlphaFloatingOverlayController(app, () -> owner);
        var session = new AlphaVoiceInteractionSession(app, new AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool(app));
        var client = overlay.chatClientForTest();
        var channel = voiceChannel();
        assertTrue(channel.open(1, "fixture-token", Path.of("/tmp/voice-fixture.sock")));
        client.configureAgentForTest(() -> channel, () -> {}, null, 500L, 20L);
        var release = new AtomicReference<Consumer<JSONObject>>();
        var token = new AtomicReference<String>();
        overlay.setSpeechDispatchForTest((plugin, method, id, options, resolve, reject) -> {
            switch (method) {
                case "synthesizeLocal" -> resolve.accept(new JSONObject(java.util.Map.of("playbackId", "answer")));
                case "play", "cancel" -> resolve.accept(new JSONObject());
                case "stopPlayback" -> release.set(resolve);
                case "liveCaptureStatus" -> resolve.accept(new JSONObject(java.util.Map.of(
                    "available", true, "permission", true, "nativeTransport", true)));
                case "startLiveCapture" -> {
                    token.set(options.optString("captureId"));
                    resolve.accept(new JSONObject(java.util.Map.of("captureId", token.get(), "nativeAsr", true)));
                }
                case "stopLiveCapture" -> {
                    assertTrue(options.optBoolean("discard"));
                    resolve.accept(new JSONObject(java.util.Map.of("captureId", token.get(), "serverClosed", true)));
                }
                default -> throw new AssertionError(method);
            }
            return true;
        });
        var main = ShadowLooper.shadowMainLooper();
        try {
            overlay.onForegroundWindowChanged("ai.alphacompute.native.notes", "Notes", false, false);
            overlay.attachFallbackService(app);
            main.idleFor(Duration.ofMillis(32));
            overlay.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, null);
            main.idleFor(Duration.ofMillis(400));
            var root = overlay.debugSheetWindowRoot();
            var wave = root.findViewById(R.id.alpha_overlay_voice_waveform);
            var mic = root.findViewById(R.id.alpha_overlay_voice_pause);
            var stop = root.findViewById(R.id.alpha_overlay_voice_stop);
            android.widget.EditText composer = root.findViewById(R.id.alpha_overlay_input);
            android.widget.TextView phase = ReflectionHelpers.getField(overlay, "sheetVoiceLabel");
            assertTrue(client.speakText("The answer is twenty-eight."));
            main.idleFor(Duration.ofMillis(32));
            assertTrue(phase.isShown());
            assertEquals("Speaking", phase.getText());
            assertTrue(wave.performClick());
            main.idleFor(Duration.ofMillis(32));
            assertEquals("Connecting", phase.getText());
            assertFalse(wave.isEnabled());
            assertFalse(mic.isEnabled());
            assertEquals("Microphone status unconfirmed", mic.getContentDescription());
            assertTrue(stop.isShown() && stop.isEnabled());
            mic.performClick();
            assertFalse(client.isVoicePaused());
            assertNull(token.get());
            release.get().accept(new JSONObject());
            assertEquals("Listening", phase.getText());
            assertTrue(wave.isEnabled());
            assertTrue(mic.isEnabled());
            assertEquals("Mute microphone", mic.getContentDescription());
            var partial = new JSONObject().put("turnId", "second").put("text", "and what");
            var event = new JSONObject().put("captureId", token.get()).put("soFar", partial);
            client.handleSpeechEvent("liveCaptureTranscript", event, 1);
            android.widget.TextView bubble = ReflectionHelpers.getField(overlay, "voiceInterimBubble");
            assertTrue(bubble.isShown());
            assertEquals("and what", bubble.getText());
            partial.put("text", "and what is twice that");
            client.handleSpeechEvent("liveCaptureTranscript", event, 2);
            assertEquals("and what is twice that", bubble.getText());
            assertTrue(composer.getText().toString().isEmpty());
            assertTrue(stop.performClick());
            client.handleSpeechEvent("liveCaptureTranscript", event, 3);
            assertFalse(bubble.isShown());
            assertFalse(client.isVoiceActivityActive());
            assertTrue(client.recorderReleased());
            assertTrue(composer.getText().toString().isEmpty());

            token.set(null);
            release.set(null);
            assertTrue(client.speakText("A reply the owner stops."));
            main.idleFor(Duration.ofMillis(32));
            assertTrue(wave.performClick());
            assertFalse(mic.isEnabled());
            assertTrue(stop.performClick());
            release.get().accept(new JSONObject());
            assertNull(token.get());
            assertFalse(client.isVoiceActivityActive());
            assertTrue(client.recorderReleased());

            var local = session.new CoreAssistVisit();
            for (var visit : List.of(local, session.new CoreAssistVisit())) {
                boolean assistant = visit == local;
                token.set(null);
                release.set(null);
                overlay.onForegroundWindowChanged(assistant ? "ai.alphacompute.native.assistant" : "ai.alphacompute.native.notes",
                    assistant ? "AssistantActivity" : "Notes", false, false);
                main.idleFor(Duration.ofMillis(32));
                ReflectionHelpers.setField(session, "coreAssistVisit", visit);
                overlay.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, visit);
                main.idleFor(Duration.ofMillis(400));
                if (assistant) ReflectionHelpers.setField(visit, "localAssistant", true);
                assertTrue(client.speakText("One more answer."));
                main.idleFor(Duration.ofMillis(32));
                assertTrue(overlay.debugSheetWindowRoot().findViewById(R.id.alpha_overlay_voice_waveform).performClick());
                assertNotNull(release.get());
                assertNull(token.get());
                if (!assistant) {
                    overlay.endAssist(local);
                    assertTrue(overlay.isSheetExpanded());
                }
                ReflectionHelpers.setField(session, "coreAssistVisit", null);
                overlay.endAssist(visit);
                assertFalse(overlay.isSheetExpanded());
                if (!assistant) {
                    var dock = overlay.debugRootView();
                    assertFalse(dock.findViewById(R.id.alpha_overlay_pause).isEnabled());
                    assertTrue(dock.findViewById(R.id.alpha_overlay_cancel_control).isEnabled());
                }
                release.get().accept(new JSONObject());
                main.idleFor(Duration.ofMillis(32));
                assertEquals(!assistant, token.get() != null);
                assertEquals(!assistant, client.recorderStarted());
                assertEquals(!assistant, client.isVoiceActivityActive());
                if (!assistant) assertTrue(overlay.debugRootView().findViewById(R.id.alpha_overlay_pause).isEnabled());
                client.stopActiveVoiceSession();
                assertTrue(client.recorderReleased());
            }
        } finally {
            ReflectionHelpers.setField(session, "coreAssistVisit", null);
            overlay.detachFallbackService(app);
            main.idleFor(Duration.ofMillis(32));
            client.close();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/voice/index.md, "Story: Mute, interrupt and stop"
    @Test
    public void talkWaitsForReadAloudToReleaseFocusAndNeverResumesAStaleRequest() {
        checkPlaybackHandoff(false);
    }

    // spec/app/voice/index.md, "Story: Mute, interrupt and stop"
    @Test
    public void interruptWaitsForTheReplyToReleaseFocusAndNeverResumesAStaleRequest() {
        checkPlaybackHandoff(true);
    }

    private void checkPlaybackHandoff(boolean interrupt) {
        for (String test : List.of("playing", "synthesizing", "cancel", "stale", "owner", "refused", "timeout",
            "drain-first", "drain-last", "drain-stale")) {
            boolean draining = test.startsWith("drain-");
            if (draining && !interrupt) continue;
            var channel = voiceChannel();
            assertTrue(channel.open(1, "fixture-token", Path.of("/tmp/voice-fixture.sock")));
            var session = new AtomicReference<ai.alphacompute.alphaphone.AlphaAgentService.Session>();
            if (test.equals("owner")) session.set(new ai.alphacompute.alphaphone.AlphaAgentService.Session(1L, "owner"));
            var listener = new RecordingListener();
            var read = new AtomicReference<String>();
            var synthesis = new AtomicReference<Consumer<JSONObject>>();
            var release = new AtomicReference<Consumer<JSONObject>>();
            var drained = new AtomicReference<Consumer<JSONObject>>();
            var played = new AtomicInteger();
            var starts = new AtomicInteger();
            try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, id, options, resolve, reject) -> {
                if (answerDeviceDecoder(method, resolve)) return true;
                switch (method) {
                    case "synthesizeLocal" -> {
                        assertTrue(read.compareAndSet(null, id));
                        synthesis.set(resolve);
                    }
                    case "play" -> {
                        played.incrementAndGet();
                        resolve.accept(new JSONObject());
                    }
                    case "cancel" -> {
                        assertEquals(read.get(), options.optString("requestId"));
                        resolve.accept(new JSONObject());
                    }
                    case "stopPlayback" -> {
                        assertEquals(read.get(), options.optString("requestId"));
                        assertTrue(release.compareAndSet(null, resolve));
                        if (test.equals("refused")) reject.accept("UNAVAILABLE", "Playback still active");
                    }
                    case "startRecording" -> {
                        starts.incrementAndGet();
                        resolve.accept(new JSONObject(java.util.Map.of("recordingId", "mic", "status", "recording")));
                    }
                    case "cancelRecording" -> {
                        if (!draining || !drained.compareAndSet(null, resolve)) resolve.accept(new JSONObject());
                    }
                    default -> throw new AssertionError(method);
                }
                return true;
            }, null, null, session::get)) {
                client.configureAgentForTest(() -> channel, null, null, 500L, 20L);
                if (draining) {
                    client.toggleVoiceInput(listener.transcripts::add);
                    client.stopActiveVoiceSession();
                    assertNotNull(drained.get());
                    assertEquals(1, starts.getAndSet(0));
                }
                var playback = new JSONObject(java.util.Map.of("playbackId", "reading"));
                assertTrue(interrupt ? client.speakText("An answer") : client.readMessageAloud("A previous answer"));
                if (!test.equals("synthesizing")) synthesis.get().accept(playback);
                if (interrupt) client.interruptSpeechAndListen();
                else client.toggleVoiceInput(listener.transcripts::add);
                assertNotNull(release.get());
                assertEquals(0, starts.get());
                assertFalse(client.finishCurrentRecording());
                if (!test.equals("refused")) assertFalse(client.readMessageAloud("Another answer"));
                if (test.equals("cancel")) client.stopActiveVoiceSession();
                if (test.equals("timeout")) ShadowLooper.shadowMainLooper().idleFor(Duration.ofSeconds(3));
                if (test.equals("stale")) client.invalidateResident();
                if (test.equals("owner")) session.set(new ai.alphacompute.alphaphone.AlphaAgentService.Session(1L, "other"));
                if (test.equals("synthesizing")) synthesis.get().accept(playback);
                assertEquals(test.equals("synthesizing") ? 0 : 1, played.get());
                if (test.equals("drain-first")) {
                    drained.get().accept(new JSONObject());
                    assertEquals(0, starts.get());
                }
                release.get().accept(new JSONObject());
                release.get().accept(new JSONObject());
                if (test.equals("drain-last") || test.equals("drain-stale")) {
                    assertEquals(0, starts.get());
                    if (test.equals("drain-stale")) client.invalidateResident();
                    drained.get().accept(new JSONObject());
                }
                boolean active = Set.of("playing", "synthesizing", "drain-first", "drain-last").contains(test);
                assertEquals(active ? 1 : 0, starts.get());
                assertEquals(active, client.recorderStarted());
                if (active) {
                    assertTrue(client.toggleSpeakerMuted());
                    assertFalse(client.readMessageAloud("Do not play into the microphone"));
                    assertTrue(client.isSpeakerMuted());
                    client.stopActiveVoiceSession();
                }
                assertFalse(client.isVoiceActivityActive());
                assertTrue(listener.transcripts.isEmpty());
            }
        }
    }

    // spec/app/voice/index.md, "Story: Hold a spoken conversation"
    @Test
    public void localRecognitionKeepsOnlyAnOwnedFinalAfterConfirmedClose() throws Exception {
        for (String test : List.of("auto", "manual", "cancel", "stale", "replaced", "failed-close", "fallback", "permission-denied", "barge", "resume",
            "empty-then-speech", "empty-on-finish", "released-locally", "wrong-close-id", "zero-duration", "bad-duration",
            "call-on-start", "call-active")) {
            var channel = voiceChannel();
            assertTrue(channel.open(1, "fixture-token", Path.of("/tmp/voice-fixture.sock")));
            var session = new AtomicReference<>(new ai.alphacompute.alphaphone.AlphaAgentService.Session(1L, "fixture"));
            var listener = new RecordingListener();
            var events = new ArrayList<String>();
            var token = new AtomicReference<String>();
            var finish = new AtomicReference<Consumer<JSONObject>>();
            var release = new AtomicReference<Consumer<JSONObject>>();
            var discard = new AtomicBoolean();
            try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, request, options, resolve, reject) -> {
                assertEquals("AlphaVoiceCloud", plugin);
                events.add(method);
                switch (method) {
                    case "liveCaptureStatus" -> resolve.accept(new JSONObject(java.util.Map.of(
                        "available", !test.equals("fallback"), "nativeTransport", true, "permission", !test.equals("permission-denied"))));
                    case "localSpeechStatus" -> answerDeviceDecoder(method, resolve);
                    case "startLiveCapture" -> {
                        token.set(options.optString("captureId"));
                        assertTrue(options.optBoolean("nativeAsr"));
                        assertEquals("1", options.optString("ownerId"));
                        if (test.equals("call-on-start")) reject.accept("call-active", "Voice is paused");
                        else resolve.accept(new JSONObject(java.util.Map.of("captureId", token.get(), "nativeAsr", true)));
                    }
                    case "stopLiveCapture" -> {
                        assertEquals(token.get(), options.optString("captureId"));
                        discard.set(options.optBoolean("discard"));
                        finish.set(resolve);
                    }
                    case "startRecording" -> resolve.accept(new JSONObject(java.util.Map.of("recordingId", "fallback", "status", "recording")));
                    case "cancelRecording" -> resolve.accept(new JSONObject());
                    case "synthesizeLocal" -> resolve.accept(new JSONObject(java.util.Map.of("playbackId", "answer")));
                    case "play", "cancel" -> resolve.accept(new JSONObject());
                    case "stopPlayback" -> release.set(resolve);
                    default -> throw new AssertionError(method);
                }
                return true;
            }, null, null, session::get)) {
                client.configureAgentForTest(() -> channel, null, null, 500L, 20L);
                client.toggleVoiceInput(listener.transcripts::add);
                assertEquals("Starting microphone…", listener.statusTexts.get(0));
                if (test.equals("permission-denied")) {
                    assertEquals(List.of("liveCaptureStatus"), events);
                    assertFalse(client.isVoiceActivityActive());
                    assertTrue(client.recorderReleased());
                    continue;
                }
                if (test.equals("call-on-start")) {
                    assertEquals(List.of("Starting microphone…", ""), listener.statusTexts);
                    assertEquals(List.of("liveCaptureStatus", "startLiveCapture", "stopLiveCapture"), events);
                    assertTrue(discard.get());
                    finish.get().accept(new JSONObject().put("captureId", token.get()).put("serverClosed", true));
                    assertTrue(client.recorderReleased());
                    assertFalse(client.isVoiceActivityActive());
                    continue;
                }
                assertEquals("Listening…", listener.statusTexts.get(1));
                assertTrue(client.recorderStarted());
                assertFalse(client.readMessageAloud("Do not play while capturing"));
                if (test.equals("fallback")) {
                    assertEquals(List.of("liveCaptureStatus", "localSpeechStatus", "startRecording"), events);
                    client.stopActiveVoiceSession();
                    assertTrue(client.recorderReleased());
                    continue;
                }
                if (test.equals("resume")) {
                    String previous = token.get();
                    client.pauseVoiceCapture();
                    assertTrue(discard.get());
                    client.resumeVoiceCapture();
                    assertEquals(previous, token.get());
                    assertFalse(client.recorderStarted());
                    events.clear();
                    finish.getAndSet(null).accept(new JSONObject().put("captureId", previous).put("serverClosed", true));
                    assertEquals(List.of("liveCaptureStatus", "startLiveCapture"), events);
                    assertFalse(previous.equals(token.get()));
                    assertTrue(client.recorderStarted());
                }
                String id = token.get();
                assertNotNull(id);
                var part = new JSONObject().put("turnId", "turn").put("text", "first words");
                var result = new JSONObject().put("turnId", "turn").put("text", "final words");
                client.handleSpeechEvent("liveCaptureTranscript", new JSONObject().put("final", result), 1);
                client.handleSpeechEvent("liveCaptureTranscript", new JSONObject().put("captureId", "old").put("final", result), 2);
                client.handleSpeechEvent("liveCaptureFrames", new JSONObject().put("captureId", id).put("peak", 0.42), 3);
                assertEquals(1, listener.levels.size());
                client.handleSpeechEvent("liveCaptureTranscript", new JSONObject().put("captureId", id).put("soFar", part), 4);
                assertEquals(List.of("first words"), listener.partials);
                assertTrue(listener.transcripts.isEmpty());
                if (test.equals("empty-then-speech") || test.equals("empty-on-finish")) {
                    boolean closing = test.equals("empty-on-finish");
                    if (closing) assertTrue(client.finishCurrentRecording());
                    var blank = new JSONObject().put("turnId", "turn").put("text", "  ");
                    client.handleSpeechEvent("liveCaptureTranscript", new JSONObject().put("captureId", id).put("final", blank), 5);
                    client.handleSpeechEvent("liveCaptureTranscript", new JSONObject().put("captureId", id).put("soFar", part), 5);
                    client.handleSpeechEvent("liveCaptureTranscript", new JSONObject().put("captureId", id).put("final", result), 5);
                    assertEquals(List.of("first words", ""), listener.partials);
                    assertTrue(listener.transcripts.isEmpty());
                    assertEquals(!closing, client.recorderStarted());
                    assertEquals(closing ? 1 : 0, java.util.Collections.frequency(events, "stopLiveCapture"));
                    var next = new JSONObject().put("turnId", "next").put("text", "next words");
                    client.handleSpeechEvent("liveCaptureTranscript", new JSONObject().put("captureId", id).put("soFar", next), 5);
                    assertEquals(closing ? List.of("first words", "") : List.of("first words", "", "next words"), listener.partials);
                    result = new JSONObject().put("turnId", "next").put("text", "final words");
                }
                if (test.equals("barge")) {
                    client.speakText("First answer.");
                    client.handleSpeechEvent("liveCaptureBargeIn", new JSONObject().put("captureId", id), 5);
                    assertTrue(events.contains("stopPlayback"));
                }
                if (test.equals("call-active")) {
                    var call = new JSONObject().put("error", "call-active");
                    client.handleSpeechEvent("liveCaptureEnded", call.put("captureId", "old"), 5);
                    assertTrue(client.recorderStarted());
                    client.handleSpeechEvent("liveCaptureEnded", call.put("captureId", id), 5);
                    assertEquals("", listener.statusTexts.get(listener.statusTexts.size() - 1));
                    assertFalse(client.recorderReleased());
                }
                if (test.equals("manual")) assertTrue(client.finishCurrentRecording());
                if (test.equals("cancel") || test.equals("barge")) client.stopActiveVoiceSession();
                if (test.equals("stale")) session.set(null);
                if (test.equals("replaced")) assertTrue(channel.retire(1));
                var answer = new JSONObject().put("captureId", id).put("final", result);
                client.handleSpeechEvent("liveCaptureTranscript", answer, 6);
                client.handleSpeechEvent("liveCaptureTranscript", answer, 7);
                assertTrue(listener.transcripts.isEmpty());
                assertEquals(1, java.util.Collections.frequency(events, "stopLiveCapture"));
                assertEquals(Set.of("cancel", "stale", "replaced", "barge", "call-active").contains(test), discard.get());
                boolean closed = !Set.of("failed-close", "released-locally", "wrong-close-id", "zero-duration", "bad-duration").contains(test);
                var stopped = new JSONObject().put("captureId", test.equals("wrong-close-id") ? "other" : id)
                    .put("serverClosed", closed);
                if (test.equals("released-locally") || test.equals("wrong-close-id")) stopped.put("durationMs", 6500L);
                if (test.equals("zero-duration")) stopped.put("durationMs", 0);
                if (test.equals("bad-duration")) stopped.put("durationMs", "6500");
                if (test.equals("released-locally")) {
                    client.toggleVoiceInput(listener.transcripts::add);
                    assertEquals(id, token.get());
                    assertFalse(client.recorderStarted());
                }
                finish.get().accept(stopped);
                assertEquals(test, closed || test.equals("released-locally"), client.recorderReleased());
                client.handleSpeechEvent("liveCaptureTranscript", answer, 8);
                boolean sent = Set.of("manual", "auto", "resume", "empty-then-speech").contains(test);
                assertEquals(test, sent ? List.of("final words") : List.of(), listener.transcripts);
                assertFalse(client.isVoiceActivityActive());
                assertFalse(client.finishCurrentRecording());
                if (!closed) {
                    if (!test.equals("released-locally")) {
                        client.toggleVoiceInput(listener.transcripts::add);
                        assertEquals(test, id, token.get());
                        assertFalse(client.isVoiceActivityActive());
                        assertFalse(client.readMessageAloud("Wait for the microphone"));
                        assertFalse(client.recorderReleased());
                        var released = new JSONObject().put("captureId", id).put("serverClosed", false).put("durationMs", 10);
                        if (test.equals("zero-duration")) {
                            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(1999));
                            assertEquals(1, java.util.Collections.frequency(events, "stopLiveCapture"));
                            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(1));
                            assertEquals(2, java.util.Collections.frequency(events, "stopLiveCapture"));
                            assertTrue(discard.get());
                            finish.get().accept(stopped);
                            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(3999));
                            assertEquals(2, java.util.Collections.frequency(events, "stopLiveCapture"));
                            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(1));
                            assertEquals(3, java.util.Collections.frequency(events, "stopLiveCapture"));
                        } else {
                            client.onSheetVisible();
                            client.onSheetVisible();
                            assertEquals(2, java.util.Collections.frequency(events, "stopLiveCapture"));
                        }
                        assertTrue(discard.get());
                        finish.get().accept(released);
                    }
                    assertTrue(client.recorderReleased());
                    assertEquals(1, java.util.Collections.frequency(events, "startLiveCapture"));
                    assertTrue(listener.transcripts.isEmpty());
                    client.toggleVoiceInput(listener.transcripts::add);
                    assertFalse(id.equals(token.get()));
                    assertTrue(client.recorderStarted());
                    client.stopActiveVoiceSession();
                    finish.get().accept(new JSONObject().put("captureId", token.get()).put("serverClosed", true));
                    assertTrue(client.recorderReleased());
                }
                if (test.equals("auto")) {
                    assertTrue(client.speakText("The answer is twenty-eight."));
                    client.interruptSpeechAndListen();
                    assertFalse(client.recorderStarted());
                    assertEquals(id, token.get());
                    release.get().accept(new JSONObject());
                    release.get().accept(new JSONObject());
                    String next = token.get();
                    assertFalse(id.equals(next));
                    assertEquals(2, java.util.Collections.frequency(events, "startLiveCapture"));
                    client.handleSpeechEvent("liveCaptureTranscript", answer, 9);
                    var followUp = new JSONObject().put("captureId", next);
                    var segment = new JSONObject().put("turnId", "second").put("text", "and what");
                    client.handleSpeechEvent("liveCaptureTranscript", followUp.put("soFar", segment), 10);
                    assertEquals(List.of("first words", "and what"), listener.partials);
                    assertEquals(List.of("final words"), listener.transcripts);
                    followUp.remove("soFar");
                    followUp.put("final", segment.put("text", "and what is twice that"));
                    client.handleSpeechEvent("liveCaptureTranscript", followUp, 11);
                    assertEquals(List.of("final words"), listener.transcripts);
                    finish.get().accept(new JSONObject().put("captureId", next).put("serverClosed", true));
                    assertEquals(List.of("final words", "and what is twice that"), listener.transcripts);
                    client.interruptSpeechAndListen();
                    assertFalse(client.isVoiceActivityActive());
                }
            }
        }
    }

    @Test
    public void retireRacingStartLiveCaptureStopsOrphanedStreamWithoutLeakingMic() throws Exception {
        var channel = voiceChannel();
        assertTrue(channel.open(1, "fixture-token", Path.of("/tmp/voice-orphan-fixture.sock")));
        var session = new AtomicReference<>(new ai.alphacompute.alphaphone.AlphaAgentService.Session(1L, "fixture"));
        var listener = new RecordingListener();
        var startCallbacks = new ArrayList<Consumer<JSONObject>>();
        var startedIds = new ArrayList<String>();
        var stoppedIds = new ArrayList<String>();
        var stoppedDiscards = new ArrayList<Boolean>();
        var rejectFirstStop = new AtomicBoolean(true);

        try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, request, options, resolve, reject) -> {
            switch (method) {
                case "liveCaptureStatus" -> resolve.accept(new JSONObject(java.util.Map.of(
                    "available", true, "nativeTransport", true, "permission", true)));
                case "startLiveCapture" -> {
                    startedIds.add(options.optString("captureId"));
                    startCallbacks.add(resolve);
                }
                case "stopLiveCapture" -> {
                    stoppedIds.add(options.optString("captureId"));
                    stoppedDiscards.add(options.optBoolean("discard"));
                    if (rejectFirstStop.compareAndSet(true, false)) {
                        reject.accept("UNAVAILABLE", "Capture not started yet");
                    } else {
                        resolve.accept(new JSONObject(java.util.Map.of(
                            "captureId", options.optString("captureId"), "serverClosed", true)));
                    }
                }
                case "cancel", "stopPlayback" -> {}
                default -> throw new AssertionError(method);
            }
            return true;
        }, null, null, session::get)) {
            client.configureAgentForTest(() -> channel, null, null, 500L, 20L);
            client.toggleVoiceInput(listener.transcripts::add);
            assertEquals(1, startedIds.size());
            String orphanedId = startedIds.get(0);

            client.stopActiveVoiceSession();
            assertEquals(List.of(orphanedId), stoppedIds);
            assertEquals(List.of(Boolean.TRUE), stoppedDiscards);
            assertFalse(client.recorderReleased());

            startCallbacks.get(0).accept(new JSONObject(java.util.Map.of("captureId", orphanedId, "nativeAsr", true)));
            assertEquals(List.of(orphanedId, orphanedId), stoppedIds);
            assertEquals(List.of(Boolean.TRUE, Boolean.TRUE), stoppedDiscards);
            assertTrue(client.recorderReleased());
            assertFalse(client.recorderStarted());
            assertFalse(client.isVoiceActivityActive());

            client.toggleVoiceInput(listener.transcripts::add);
            assertEquals(2, startedIds.size());
            String freshId = startedIds.get(1);
            assertFalse(orphanedId.equals(freshId));
            startCallbacks.get(1).accept(new JSONObject(java.util.Map.of("captureId", freshId, "nativeAsr", true)));
            assertTrue(client.recorderStarted());
            client.stopActiveVoiceSession();
            assertFalse(client.isVoiceActivityActive());
        } finally {
            channel.retire(1L);
        }
    }

    // spec/app/voice/index.md, "A stop that could not be confirmed keeps voice closed until the microphone and speech are confirmed off"
    @Test
    public void stalledLiveStopDropsQueuedWorkAndRequiresReleaseBeforeAFreshTap() throws Exception {
        var channel = voiceChannel();
        assertTrue(channel.open(1, "fixture-token", Path.of("/tmp/voice-watchdog-fixture.sock")));
        var session = new AtomicReference<>(new ai.alphacompute.alphaphone.AlphaAgentService.Session(1L, "fixture"));
        var listener = new RecordingListener();
        var startedIds = new ArrayList<String>();
        var stopCount = new AtomicInteger();
        var lateStop = new AtomicReference<Consumer<JSONObject>>();

        try (var client = new AlphaOverlayChatClient(app, listener, (plugin, method, request, options, resolve, reject) -> {
            switch (method) {
                case "liveCaptureStatus" -> resolve.accept(new JSONObject(java.util.Map.of(
                    "available", true, "nativeTransport", true, "permission", true)));
                case "startLiveCapture" -> {
                    String id = options.optString("captureId");
                    startedIds.add(id);
                    resolve.accept(new JSONObject(java.util.Map.of("captureId", id, "nativeAsr", true)));
                }
                case "stopLiveCapture" -> {
                    if (stopCount.incrementAndGet() == 1) lateStop.set(resolve);
                    else {
                        resolve.accept(new JSONObject(java.util.Map.of(
                            "captureId", options.optString("captureId"), "serverClosed", true)));
                    }
                }
                case "cancel", "stopPlayback" -> {}
                default -> throw new AssertionError(method);
            }
            return true;
        }, null, null, session::get)) {
            client.configureAgentForTest(() -> channel, null, null, 500L, 20L);
            client.toggleVoiceInput(listener.transcripts::add);
            assertEquals(1, startedIds.size());
            assertTrue(client.recorderStarted());

            assertTrue(client.finishCurrentRecording());
            assertEquals(1, stopCount.get());

            client.toggleVoiceInput(listener.transcripts::add);
            assertEquals(1, startedIds.size());

            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(AlphaOverlayChatClient.LIVE_STOP_TIMEOUT_MS));
            assertTrue(listener.statusTexts.contains("Voice unavailable"));
            assertTrue(listener.transcripts.isEmpty());
            assertFalse(client.isVoiceActivityActive());

            assertFalse(client.recorderReleased());
            client.toggleVoiceInput(listener.transcripts::add);
            assertEquals(1, startedIds.size());
            assertFalse(client.isVoiceActivityActive());
            assertFalse(client.recorderReleased());
            var acknowledged = new JSONObject().put("captureId", startedIds.get(0)).put("serverClosed", true);
            lateStop.get().accept(acknowledged);
            assertTrue(client.recorderReleased());
            assertFalse(client.isVoiceActivityActive());
            assertTrue(listener.transcripts.isEmpty());
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofSeconds(2));
            assertEquals(1, stopCount.get());
            client.toggleVoiceInput(listener.transcripts::add);
            assertEquals(2, startedIds.size());
            lateStop.get().accept(acknowledged);
            assertTrue(client.recorderStarted());
            assertFalse(client.recorderReleased());
            client.stopActiveVoiceSession();
            assertEquals(2, stopCount.get());
            assertFalse(client.isVoiceActivityActive());
        } finally {
            channel.retire(1L);
        }
    }

    private static Set<String> pluginMethodNames(Class<?> pluginClass) {
        Set<String> names = new HashSet<>();
        for (Class<?> cursor = pluginClass; cursor != null && cursor != Object.class; cursor = cursor.getSuperclass()) {
            for (Method method : cursor.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(PluginMethod.class)) continue;
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 1 && params[0] == PluginCall.class) {
                    names.add(method.getName());
                }
            }
        }
        return names;
    }
}

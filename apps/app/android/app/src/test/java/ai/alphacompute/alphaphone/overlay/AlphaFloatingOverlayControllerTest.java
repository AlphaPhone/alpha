// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static org.robolectric.util.ReflectionHelpers.callConstructor;
import static org.robolectric.util.ReflectionHelpers.callInstanceMethod;
import static org.robolectric.util.ReflectionHelpers.callStaticMethod;
import static org.robolectric.util.ReflectionHelpers.getField;
import static org.robolectric.util.ReflectionHelpers.setField;

import android.app.Activity;
import android.app.Application;
import android.app.DirectAction;
import android.content.ComponentName;
import android.content.Context;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.service.voice.VoiceInteractionSession;
import ai.alphacompute.ipc.AlphaIpcContract;
import android.os.Bundle;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import ai.alphacompute.control.AlphaAccessibilityService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowChoreographer;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 35)
public final class AlphaFloatingOverlayControllerTest {
    @Test public void browserDraftTicketPreservesExactUnchangedWordsOnceAndNeverStartsATurn() {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
        var owner = new ai.alphacompute.alphaphone.AlphaAgentService.Session(5, "owner");
        var current = new AtomicReference<>(owner);
        var overlay = new AlphaFloatingOverlayController(app, current::get);
        var handler = shadowOf(Looper.getMainLooper());
        AlphaOverlayChatClient client = getField(overlay, "chatClient");
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);
        try {
            overlay.onForegroundWindowChanged(AlphaIpcContract.NATIVE_BROWSER_PACKAGE, "BrowserActivity", false, false);
            overlay.attachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertNull(overlay.beginBrowserDraft("other", 5));
            assertNull(overlay.beginBrowserDraft("owner", 4));
            String ticket = overlay.beginBrowserDraft("owner", 5);
            assertNotNull(ticket);
            assertFalse(overlay.claimBrowserDraft("invalid"));
            assertFalse(overlay.commitBrowserDraft(ticket, "without a claim"));
            assertTrue(overlay.claimBrowserDraft(ticket));
            assertFalse(overlay.claimBrowserDraft(ticket));
            assertFalse(overlay.commitBrowserDraft("invalid", "ignored"));
            assertTrue(overlay.commitBrowserDraft(ticket, "  Which?\n\nTwo examples.  "));
            assertFalse(overlay.commitBrowserDraft(ticket, "repeat"));
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertTrue(overlay.isSheetExpanded());
            EditText field = getField(overlay, "inputField");
            assertEquals("  Which?\n\nTwo examples.  ", field.getText().toString());
            assertNull(getField(overlay, "capturedScreen"));
            assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
            field.setText("My work");
            ticket = overlay.beginBrowserDraft("owner", 5);
            assertTrue(overlay.claimBrowserDraft(ticket));
            assertTrue(overlay.commitBrowserDraft(ticket, "Add this"));
            assertEquals("My work\n\nAdd this", field.getText().toString());
            ticket = overlay.beginBrowserDraft("owner", 5);
            assertNotNull(ticket);
            assertTrue(overlay.claimBrowserDraft(ticket));
            field.setText("My work");
            assertFalse(overlay.commitBrowserDraft(ticket, "stale"));
            assertEquals("My work", field.getText().toString());
            field.setText("");
            ticket = overlay.beginBrowserDraft("owner", 5);
            assertNotNull(ticket);
            field.setText("transient");
            field.setText("");
            assertFalse(overlay.claimBrowserDraft(ticket));
            assertFalse(overlay.commitBrowserDraft(ticket, "changed then cleared"));
            ticket = overlay.beginBrowserDraft("owner", 5);
            assertNotNull(ticket);
            assertTrue(overlay.claimBrowserDraft(ticket));
            current.set(new ai.alphacompute.alphaphone.AlphaAgentService.Session(6, "owner"));
            assertFalse(overlay.commitBrowserDraft(ticket, "stale epoch"));
            current.set(owner);
            ticket = overlay.beginBrowserDraft("owner", 5);
            assertTrue(overlay.claimBrowserDraft(ticket));
            assertFalse(overlay.commitBrowserDraft(ticket, null));
            assertFalse(overlay.claimBrowserDraft(ticket));
            ticket = overlay.beginBrowserDraft("owner", 5);
            assertTrue(overlay.claimBrowserDraft(ticket));
            String replacement = overlay.beginBrowserDraft("owner", 5);
            assertNotNull(replacement);
            assertFalse(overlay.commitBrowserDraft(ticket, "replaced"));
            client.startNewConversation();
            assertFalse(overlay.claimBrowserDraft(replacement));
            assertFalse(overlay.commitBrowserDraft(replacement, "another chat"));
            assertEquals("", field.getText().toString());
        } finally {
            overlay.detachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);
            client.close();
            ShadowChoreographer.reset();
        }
    }

    @Test public void accessibilityDisconnectRehostsPlainDraftWithoutOldScreenOrAutoSend() {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
        assertTrue(AlphaIpcContract.isInteractiveAndUnlocked(app));
        var owner = new ai.alphacompute.alphaphone.AlphaAgentService.Session(5, "owner");
        var overlay = new AlphaFloatingOverlayController(app, () -> owner);
        var handler = shadowOf(Looper.getMainLooper());
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);
        try {
            overlay.onForegroundWindowChanged("ai.alphacompute.native.notes", "Notes", false, false);
            overlay.attachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            overlay.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, null);
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertTrue(overlay.isSheetExpanded());
            EditText original = getField(overlay, "inputField");
            String text = "  review this exact draft  ";
            original.setText(text);
            original.setSelection(2, 8);
            overlay.setCapturedScreenForTest(new AlphaOverlayChatClient.ScreenSnapshot(
                "private.app", "private label", "https://private.example", false, false, "private summary", 1, 42));
            setField(overlay, "activeWindowType", android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);
            overlay.onAccessibilityDisconnected();
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertTrue(overlay.isSheetExpanded());
            EditText replacement = getField(overlay, "inputField");
            assertTrue(replacement != original);
            assertEquals(text, replacement.getText().toString());
            assertEquals(2, replacement.getSelectionStart());
            assertEquals(8, replacement.getSelectionEnd());
            assertFalse(overlay.hasPendingExpand());
            assertNull(getField(overlay, "capturedScreen"));
            assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
        } finally {
            overlay.detachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);
            AlphaOverlayChatClient client = getField(overlay, "chatClient");
            client.close();
            ShadowChoreographer.reset();
        }
    }

    @Test public void delayedRehostRejectsChangedOwnerEpochConversationAndScreenOff() {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
        assertTrue(AlphaIpcContract.isInteractiveAndUnlocked(app));
        var owner = new ai.alphacompute.alphaphone.AlphaAgentService.Session(5, "owner");
        var serving = new AtomicReference<>(owner);
        var nextRead = new AtomicReference<>(owner);
        var overlay = new AlphaFloatingOverlayController(app, () -> serving.getAndSet(nextRead.get()));
        var handler = shadowOf(Looper.getMainLooper());
        AlphaOverlayChatClient client = getField(overlay, "chatClient");
        try {
            for (String change : List.of("owner", "epoch", "mid-restore", "thread", "screen", "expire")) {
                org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);
                serving.set(owner);
                nextRead.set(owner);
                overlay.onForegroundWindowChanged("ai.alphacompute.native.notes", "Notes", false, false);
                overlay.attachFallbackService(app);
                handler.idleFor(java.time.Duration.ofMillis(32));
                overlay.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, null);
                handler.idleFor(java.time.Duration.ofMillis(32));
                EditText original = getField(overlay, "inputField");
                assertTrue(change, overlay.isSheetExpanded());
                assertNotNull(change, original);
                original.setText("unsent");
                setField(overlay, "activeWindowType", android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);
                org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);
                overlay.onAccessibilityDisconnected();
                handler.idleFor(java.time.Duration.ofMillis(32));
                assertTrue(change, overlay.hasPendingExpand());
                switch (change) {
                    case "owner" -> serving.set(new ai.alphacompute.alphaphone.AlphaAgentService.Session(5, "other"));
                    case "epoch" -> serving.set(new ai.alphacompute.alphaphone.AlphaAgentService.Session(6, "owner"));
                    case "mid-restore" -> nextRead.set(new ai.alphacompute.alphaphone.AlphaAgentService.Session(6, "other"));
                    case "thread" -> client.adoptConversation("other-thread");
                    case "screen" -> {
                        android.content.BroadcastReceiver off = getField(overlay, "screenReceiver");
                        off.onReceive(app, new Intent(Intent.ACTION_SCREEN_OFF));
                    }
                    case "expire" -> handler.idleFor(java.time.Duration.ofMillis(AlphaFloatingOverlayController.PENDING_EXPAND_TTL_MS));
                }
                org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);
                overlay.attachFallbackService(app);
                handler.idleFor(java.time.Duration.ofMillis(32));
                assertFalse(change, overlay.hasPendingExpand());
                assertFalse(change, overlay.isSheetExpanded());
                EditText next = getField(overlay, "inputField");
                assertTrue(change, next == null || next.length() == 0);
            }
        } finally {
            overlay.detachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);
            client.close();
            ShadowChoreographer.reset();
        }
    }

    @Test public void delayedLockAndScreenOffCancelPendingAssistWithoutReplayingOnWake() {
        var host = Robolectric.buildActivity(Activity.class).setup();
        var app = host.get().getApplication();
        var display = shadowOf(app.getSystemService(android.os.PowerManager.class));
        var lock = shadowOf(app.getSystemService(android.app.KeyguardManager.class));
        try {
            lock.setIsDeviceLocked(false);
            lock.setKeyguardLocked(false);
            display.setIsInteractive(true);
            var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host.get()));
            assertTrue(AlphaIpcContract.isInteractiveAndUnlocked(app));
            setField(overlay, "assistEntry", new AlphaFloatingOverlayController.AssistEntry(
                "claim", AlphaFloatingOverlayController.AssistSource.TRUSTED, AlphaFloatingOverlayController.PillAction.TYPE,
                SystemClock.uptimeMillis() + 5_000, null, null));
            assertTrue(overlay.hasPendingAssistEntry());
            display.setIsInteractive(false);
            assertFalse(AlphaIpcContract.isInteractiveAndUnlocked(app));
            assertFalse(overlay.hasPendingAssistEntry());
            android.content.BroadcastReceiver receiver = getField(overlay, "screenReceiver");
            receiver.onReceive(app, new Intent(Intent.ACTION_SCREEN_OFF));
            display.setIsInteractive(true);
            assertNull(overlay.takeAssistEntry("claim"));
            lock.setKeyguardLocked(true);
            assertFalse(AlphaIpcContract.isInteractiveAndUnlocked(app));
            lock.setKeyguardLocked(false);
            lock.setIsDeviceLocked(true);
            assertFalse(AlphaIpcContract.isInteractiveAndUnlocked(app));
        } finally {
            display.setIsInteractive(true);
            lock.setIsDeviceLocked(false);
            lock.setKeyguardLocked(false);
            host.pause().stop().destroy();
        }
    }

    @Test public void screenRefreshNeedsAFreshShowForTheExactStillEligibleOwner() {
        var target = new android.content.ComponentName("ai.alphacompute.native.notes",
            "ai.alphacompute.nativeapp.notes.NotesActivity");
        var current = new java.util.concurrent.atomic.AtomicBoolean(true);
        var ticket = new AlphaVoiceInteractionSession.ScreenRefresh("nonce", target.getPackageName(), 500, current::get, true);
        assertTrue(ticket.accepts(510, 550, 600, target));
        assertFalse(ticket.accepts(499, 550, 600, target));
        assertFalse(ticket.accepts(510, 509, 600, target));
        assertFalse(ticket.accepts(510, 601, 600, target));
        assertFalse(ticket.accepts(510, 550, 2500, target));
        assertFalse(ticket.accepts(510, 550, 600, null));
        assertFalse(ticket.accepts(510, 550, 600, new android.content.ComponentName("other.app", "Other")));
        assertFalse(new AlphaVoiceInteractionSession.ScreenRefresh("nonce", target.getPackageName(), 500, current::get, false)
            .accepts(510, 550, 600, target));
        current.set(false);
        assertFalse(ticket.accepts(510, 550, 600, target));
    }

    @Test public void foregroundChangesRetireOldScreenAndNeverRetargetAnExistingDraft() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var host = activity.get();
            var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host));
            var handler = shadowOf(Looper.getMainLooper());
            EditText field = new EditText(host);
            setField(overlay, "inputField", field);
            setField(overlay, "mode", AlphaFloatingOverlayController.Mode.SHEET);
            setField(overlay, "sheetPresentation", new Object());
            setField(overlay, "foregroundPackage", "first.app");
            overlay.setSeeScreenEnabledForTest(true);
            var first = new AlphaOverlayChatClient.ScreenSnapshot("first.app", "First", null, false, false, "draft", 1, 42);
            overlay.setCapturedScreenForTest(first);
            var session = new AlphaVoiceInteractionSession(host, new AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool(host));
            var visit = session.new CoreAssistVisit();
            setField(session, "coreAssistVisit", visit);
            setField(overlay, "coreAssistVisit", visit);
            setField(visit, "admittedOwnedApp", true);
            field.setText("keep this question");
            overlay.onForegroundWindowChanged("first.app", "First", false, false);
            handler.idle();
            assertTrue(first == getField(overlay, "capturedScreen"));
            overlay.onForegroundWindowChanged("second.app", "Second", false, false);
            handler.idle();
            assertNull(getField(overlay, "capturedScreen"));
            assertNull(getField(overlay, "pendingScreenRefresh"));
            assertEquals("keep this question", field.getText().toString());
            assertFalse(visit.hasAdmittedOwnedApp());
            assertTrue(visit.open());
            field.setText("");
            overlay.setCapturedScreenForTest(new AlphaOverlayChatClient.ScreenSnapshot(
                "second.app", "Second", null, false, false, "", 1, 44));
            overlay.onForegroundWindowChanged("second.app", "OtherActivity", false, false);
            handler.idle();
            assertNull(getField(overlay, "capturedScreen"));
            Object refresh = getField(overlay, "pendingScreenRefresh");
            assertNotNull(refresh);
            overlay.onForegroundWindowChanged("third.app", "Third", false, false);
            handler.idle();
            assertNotNull(getField(overlay, "pendingScreenRefresh"));
            assertTrue(refresh != getField(overlay, "pendingScreenRefresh"));
            overlay.setSeeScreenEnabledForTest(false);
            handler.idleFor(java.time.Duration.ofMillis(250));
            assertNull(getField(overlay, "pendingScreenRefresh"));
            assertNull(getField(overlay, "capturedScreen"));
        }
    }

    @Test public void overlayDiagnosticsExposeConsentAndTargetContinuityWithoutContent() {
        var host = Robolectric.buildActivity(Activity.class).setup();
        try {
            var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host.get()));
            var input = new EditText(host.get());
            input.setText("private draft");
            setField(overlay, "inputField", input);
            setField(overlay, "mode", AlphaFloatingOverlayController.Mode.SHEET);
            setField(overlay, "foregroundPackage", "private.app");
            overlay.setSeeScreenEnabledForTest(true);
            overlay.setCapturedScreenForTest(new AlphaOverlayChatClient.ScreenSnapshot(
                "private.app", "private label", "https://private.example", false, false, "private summary", 1, 42));
            var output = new java.io.StringWriter();
            var writer = new java.io.PrintWriter(output);
            overlay.dumpState(writer);
            assertFalse(output.toString().contains("private"));
            assertEquals(BuildConfig.DEBUG, output.toString().contains("screenReady=true screenCurrent=true"));
            assertEquals(BuildConfig.DEBUG, output.toString().contains("composerBusy=true attachments=0"));
            assertEquals(BuildConfig.DEBUG, output.toString().contains("recorderStarted=false recorderReleased=true handoffConfirmed=false"));
            setField(overlay, "foregroundPackage", "other.app");
            output.getBuffer().setLength(0);
            overlay.dumpState(writer);
            assertFalse(output.toString().contains("screenCurrent=true"));
            overlay.setSeeScreenEnabledForTest(false);
            output.getBuffer().setLength(0);
            overlay.dumpState(writer);
            assertFalse(output.toString().contains("screenReady=true"));
            assertFalse(output.toString().contains("private"));
        } finally {
            host.pause().stop().destroy();
        }
    }

    @Test public void systemGestureOnlyAdmitsContextWhileVoiceRequiresAnUnconsumedTrustedEntry() {
        int assist = VoiceInteractionSession.SHOW_WITH_ASSIST;
        int gesture = VoiceInteractionSession.SHOW_SOURCE_ASSIST_GESTURE;
        assertFalse(AlphaVoiceInteractionSession.admitsAssist(false, assist));
        assertFalse(AlphaVoiceInteractionSession.admitsAssist(true, gesture));
        assertTrue(AlphaVoiceInteractionSession.admitsAssist(false, assist | gesture));
        assertTrue(AlphaVoiceInteractionSession.admitsAssist(true, assist));
        assertEquals(AlphaFloatingOverlayController.PillAction.TYPE, AlphaVoiceInteractionSession.activation(null));
        var host = Robolectric.buildActivity(Activity.class).setup();
        try {
            var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host.get()));
            var request = new AlphaFloatingOverlayController.AssistEntry("once",
                AlphaFloatingOverlayController.AssistSource.TRUSTED, AlphaFloatingOverlayController.PillAction.TALK,
                SystemClock.uptimeMillis() + 1000L, null, null);
            setField(overlay, "assistEntry", request);
            assertNull(overlay.takeAssistEntry("other"));
            assertEquals(AlphaFloatingOverlayController.PillAction.TALK, AlphaVoiceInteractionSession.activation(overlay.takeAssistEntry("once")));
            assertNull(overlay.takeAssistEntry("once"));
            setField(overlay, "assistEntry", request);
            overlay.onResidentChanged();
            assertNull(overlay.takeAssistEntry("once"));
            setField(overlay, "assistEntry", new AlphaFloatingOverlayController.AssistEntry("old",
                AlphaFloatingOverlayController.AssistSource.TRUSTED, AlphaFloatingOverlayController.PillAction.SEND,
                SystemClock.uptimeMillis(), null, "stale"));
            assertNull(overlay.takeAssistEntry("old"));
        } finally {
            host.pause().stop().destroy();
        }
    }

    @Test public void splitVoiceTransferWaitsForNextWindowAndStopsAtDismissalOrOwnerChange() {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var host = Robolectric.buildActivity(Activity.class).setup();
        var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host.get()));
        AlphaOverlayChatClient client = getField(overlay, "chatClient");
        var calls = new ArrayList<String>();
        client.setSpeechDispatchForTest((plugin, method, id, options, resolve, reject) -> calls.add(method));
        var handler = shadowOf(Looper.getMainLooper());
        Runnable enterSplit = () -> {
            overlay.onForegroundWindowChanged(AlphaFloatingOverlayController.NATIVE_OVERLAY_PACKAGE, "Sheet", false, false);
            handler.idle();
            overlay.continueVoiceFromHandoff("alpha-overlay", "", "part", false, () -> true);
        };
        Runnable enterOther = () -> {
            overlay.onForegroundWindowChanged("another.app", "Editor", false, false);
            handler.idle();
        };
        try {
            enterSplit.run();
            assertTrue(calls.isEmpty());
            enterOther.run();
            enterOther.run();
            assertEquals(List.of("startRecording"), calls);
            client.stopActiveVoiceSession();
            calls.clear();

            enterSplit.run();
            overlay.collapseToPill();
            enterOther.run();
            enterSplit.run();
            overlay.onResidentChanged();
            enterOther.run();
            enterSplit.run();
            overlay.onForegroundWindowChanged("protected", "Login", true, false);
            enterOther.run();
            enterSplit.run();
            overlay.continueVoiceFromHandoff("alpha-overlay", "", "changed", false, () -> false);
            enterOther.run();
            enterSplit.run();
            handler.idleFor(java.time.Duration.ofMillis(AlphaFloatingOverlayController.PENDING_EXPAND_TTL_MS));
            enterOther.run();
            assertTrue(calls.isEmpty());
        } finally {
            client.close();
            host.pause().stop().destroy();
        }
    }

    @Test public void stagedTranscriptIsPlainDraftWithoutControlFlagsOrOpaqueMetadata() {
        var source = new Intent(AlphaIpcContract.ACTION_STAGE_ATTACHMENT)
            .putExtra(AlphaIpcContract.EXTRA_ATTACHMENT_KIND, "speech")
            .putExtra(AlphaIpcContract.EXTRA_ATTACHMENT_META, "{\"transcript\":\"hello\",\"private\":true}")
            .putExtra("start_voice", true).putExtra("prompt", "send me");
        var draft = AlphaOverlayIntakeActivity.draftIntent(source);
        assertNotNull(draft);
        assertEquals(Intent.ACTION_SEND, draft.getAction());
        assertEquals("text/plain", draft.getType());
        assertEquals("hello", draft.getStringExtra(Intent.EXTRA_TEXT));
        assertEquals(1, draft.getExtras().size());
        assertNull(AlphaOverlayIntakeActivity.draftIntent(source.putExtra(AlphaIpcContract.EXTRA_ATTACHMENT_META, "{}")));
        assertNull(AlphaOverlayIntakeActivity.draftIntent(source.putExtra(AlphaIpcContract.EXTRA_ATTACHMENT_META, "[")));
        source.removeExtra(AlphaIpcContract.EXTRA_ATTACHMENT_META);
        assertNull(AlphaOverlayIntakeActivity.draftIntent(source.putExtra(Intent.EXTRA_TEXT, "a".repeat(AlphaIpcContract.MAX_INTENT_PAYLOAD_BYTES + 1))));
        source.putExtra(Intent.EXTRA_TEXT, "before sending");
        assertNotNull(AlphaOverlayIntakeActivity.draftIntent(source.putExtra(AlphaIpcContract.EXTRA_ATTACHMENT_KIND, "transcript")));
        assertNull(AlphaOverlayIntakeActivity.draftIntent(source.putExtra(AlphaIpcContract.EXTRA_ATTACHMENT_KIND, "unknown")));
    }

    @Test public void stagedFileCarriesOnlyOneGrantedContentUri() {
        Uri uri = Uri.parse("content://photos/one");
        var source = new Intent(AlphaIpcContract.ACTION_STAGE_ATTACHMENT)
            .putExtra(AlphaIpcContract.EXTRA_ATTACHMENT_KIND, "file")
            .setType("image/png").addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        source.setClipData(ClipData.newRawUri("", uri));
        assertNull(AlphaOverlayIntakeActivity.draftIntent(source));
        source.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Intent draft = AlphaOverlayIntakeActivity.draftIntent(source);
        assertNotNull(draft);
        assertEquals(Intent.ACTION_SEND, draft.getAction());
        assertEquals("image/png", draft.getType());
        assertEquals(uri, draft.getClipData().getItemAt(0).getUri());
        assertEquals(uri, draft.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class));
        assertTrue((draft.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
        assertEquals(0, draft.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        source.getClipData().addItem(new ClipData.Item(uri));
        assertNull(AlphaOverlayIntakeActivity.draftIntent(source));
        source.setClipData(null);
        assertNull(AlphaOverlayIntakeActivity.draftIntent(source));
        assertNull(AlphaOverlayIntakeActivity.draftIntent(source.setData(Uri.parse("file:///secret"))));
    }

    @Test public void inboxPromptsCannotFollowAnAccountChangeOrAnAgentRestart() {
        var serving = new ai.alphacompute.alphaphone.AlphaAgentService.Session(8L, "current");
        var request = new Intent(AlphaFloatingOverlayService.ACTION_ASK_ALPHA)
            .putExtra("requested_elapsed_ms", 1_000L);
        assertTrue(AlphaFloatingOverlayService.acceptsAppAsk(request, null, 1_000L));
        request.putExtra("assist_package", "ai.alphacompute.native.inbox");
        assertFalse(AlphaFloatingOverlayService.acceptsAppAsk(request, serving, 1_000L));
        request.putExtra(AlphaIpcContract.EXTRA_OWNER_SCOPE, "current");
        assertFalse(AlphaFloatingOverlayService.acceptsAppAsk(request, serving, 1_000L));
        request.putExtra(AlphaIpcContract.EXTRA_OWNER_EPOCH, 8L);
        assertTrue(AlphaFloatingOverlayService.acceptsAppAsk(request, serving, 6_000L));
        assertFalse(AlphaFloatingOverlayService.acceptsAppAsk(request, null, 6_000L));
        assertFalse(AlphaFloatingOverlayService.acceptsAppAsk(request, serving, 6_001L));
        assertFalse(AlphaFloatingOverlayService.acceptsAppAsk(request, serving, 999L));
        request.putExtra(AlphaIpcContract.EXTRA_OWNER_EPOCH, 9L);
        assertFalse(AlphaFloatingOverlayService.acceptsAppAsk(request, serving, 2_000L));
        request.putExtra(AlphaIpcContract.EXTRA_OWNER_EPOCH, 8L).putExtra(AlphaIpcContract.EXTRA_OWNER_SCOPE, "other");
        assertFalse(AlphaFloatingOverlayService.acceptsAppAsk(request, serving, 2_000L));
    }

    @Test public void voiceContinuationRequiresAFreshRequestForTheServingOwnerAndEpoch() {
        var serving = new ai.alphacompute.alphaphone.AlphaAgentService.Session(8L, "current");
        var request = new android.content.Intent(AlphaFloatingOverlayService.ACTION_HANDOFF_VOICE)
            .putExtra("handoff_source", "native-assistant")
            .putExtra("handoff_heard", "")
            .putExtra("handoff_conversation", "first")
            .putExtra("handoff_owner_scope", "current")
            .putExtra("handoff_epoch", 8L)
            .putExtra("requested_elapsed_ms", 1_000L);
        assertTrue(AlphaFloatingOverlayService.acceptsVoiceHandoff(request, serving, 6_000L));
        assertFalse(AlphaFloatingOverlayService.acceptsVoiceHandoff(request, serving, 6_001L));
        assertFalse(AlphaFloatingOverlayService.acceptsVoiceHandoff(request, serving, 999L));
        assertFalse(AlphaFloatingOverlayService.acceptsVoiceHandoff(request, null, 2_000L));
        request.putExtra("handoff_new_conversation", true);
        assertFalse(AlphaFloatingOverlayService.acceptsVoiceHandoff(request, serving, 2_000L));
        request.putExtra("handoff_conversation", "");
        assertTrue(AlphaFloatingOverlayService.acceptsVoiceHandoff(request, serving, 2_000L));
        request.putExtra("handoff_new_conversation", "true");
        assertFalse(AlphaFloatingOverlayService.acceptsVoiceHandoff(request, serving, 2_000L));
        request.removeExtra("handoff_new_conversation");
        request.removeExtra("handoff_conversation");
        assertFalse(AlphaFloatingOverlayService.acceptsVoiceHandoff(request, serving, 2_000L));
        request.putExtra("handoff_conversation", "first");
        request.putExtra("handoff_owner_scope", "another");
        assertFalse(AlphaFloatingOverlayService.acceptsVoiceHandoff(request, serving, 2_000L));
        request.putExtra("handoff_owner_scope", "current").putExtra("handoff_epoch", 7L);
        assertFalse(AlphaFloatingOverlayService.acceptsVoiceHandoff(request, serving, 2_000L));
    }

    @Test public void readsOnlyTheCurrentSheetControlsFromTheExactHudActivity() {
        var hud = new ComponentName("ai.alphacompute.os.overlay", "ai.alphacompute.os.overlay.AlphaPhoneUseHudActivity");
        var sibling = new ComponentName(hud.getPackageName(), "ai.alphacompute.os.overlay.AlphaAssistSheetActivity");
        var collapsed = "phone-use-hud-collapsed";
        var expand = hudAction(collapsed, "Expand HUD sheet");
        assertEquals("Phone Use HUD", AlphaNativeScreen.Offer.parse(hud, List.of(expand), 1).text());
        assertNull(AlphaNativeScreen.Offer.parse(sibling, List.of(expand), 1));
        for (String label : List.of("Digest", "Phone Use", "Collapse HUD sheet", "Stop", "Resume", "Take Over", "Close HUD")) {
            assertNull(AlphaNativeScreen.Offer.parse(hud, List.of(hudAction(collapsed, label)), 1));
        }
        for (boolean phone : List.of(true, false)) {
            var layer = phone ? "phone-use-hud-phone" : "phone-use-hud-digest";
            var selected = phone ? "Phone Use" : "Digest";
            var alternate = phone ? "Digest" : "Phone Use";
            var offer = AlphaNativeScreen.Offer.parse(hud, List.of(hudAction(layer, alternate),
                hudAction(layer, "Collapse HUD sheet")), 2);
            assertEquals(selected, offer.text());
            assertEquals(2, offer.actions().size());
            assertNull(AlphaNativeScreen.Offer.parse(sibling, List.of(hudAction(layer, alternate)), 2));
            for (String label : List.of(selected, "Expand HUD sheet", "Stop", "Resume", "Take Over", "Close HUD")) {
                assertNull(AlphaNativeScreen.Offer.parse(hud, List.of(hudAction(layer, label)), 2));
            }
        }
    }

    private static DirectAction hudAction(String layer, String label) {
        return nativeAction("phone-use-hud", layer, "button", label);
    }

    @Test public void admitsClearSearchOnlyOnNativeSearchLists() {
        record SearchLists(String view, ComponentName component, List<String> shown, String covered) {}
        var lists = List.of(
            new SearchLists("notes", new ComponentName("ai.alphacompute.native.notes", "ai.alphacompute.nativeapp.notes.NotesActivity"),
                List.of("notes-list"), "notes-editor"),
            new SearchLists("phone", new ComponentName("ai.alphacompute.native.phone", "ai.alphacompute.nativeapp.phone.PhoneActivity"),
                List.of("phone-recents", "phone-contacts"), "phone-keypad"),
            new SearchLists("messages", new ComponentName("ai.alphacompute.native.messages", "ai.alphacompute.nativeapp.messages.MessagesActivity"),
                List.of("messages-list"), "messages-thread"));
        for (var surface : lists) {
            for (String layer : surface.shown()) {
                var clear = nativeAction(surface.view(), layer, "button", "Clear search");
                clear.getExtras().putString("value", "Private query");
                var offer = AlphaNativeScreen.Offer.parse(surface.component(), List.of(clear), 1);
                assertNotNull(offer);
                assertEquals(1, offer.actions().size());
                assertFalse(offer.summary().contains("Private query"));
                assertNull(AlphaNativeScreen.Offer.parse(surface.component(), List.of(
                    nativeAction(surface.view(), layer, "field", "Clear search")), 1));
                assertNull(AlphaNativeScreen.Offer.parse(new ComponentName(surface.component().getPackageName(), "OtherActivity"), List.of(clear), 1));
            }
            assertNull(AlphaNativeScreen.Offer.parse(surface.component(), List.of(
                nativeAction(surface.view(), surface.covered(), "button", "Clear search")), 1));
        }
    }

    @Test public void readsNativeNotesCardsAndOnlyCloseFromCoveredLayers() {
        var notes = new ComponentName("ai.alphacompute.native.notes", "ai.alphacompute.nativeapp.notes.NotesActivity");
        var sibling = new ComponentName(notes.getPackageName(), "ai.alphacompute.nativeapp.notes.OtherActivity");
        var list = "notes-list";
        var openFirst = nativeAction("notes", list, "button", "Open note in position 1");
        var openSecond = nativeAction("notes", list, "button", "Open note in position 2");
        openSecond.getExtras().putString("text", "Private note title");
        var notesList = AlphaNativeScreen.Offer.parse(notes, List.of(
            nativeAction("notes", list, "field", "Search your notes"), openFirst, openSecond), 1);
        assertNotNull(notesList);
        assertEquals(3, notesList.actions().size());
        assertFalse(notesList.text().contains("Private note title"));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(openSecond,
            new DirectAction.Builder("different-note-action").setExtras(openSecond.getExtras()).build()), 1));
        assertNull(AlphaNativeScreen.Offer.parse(sibling, List.of(openSecond), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(
            nativeAction("notes", list, "field", "Open note in position 2")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(
            nativeAction("notes", "notes-editor", "button", "Open note in position 2")), 1));
        for (String label : List.of("Open note in position 0", "Open note in position 02", "Open note in position 2147483648", "Open Private note title")) {
            assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", list, "button", label)), 1));
        }
        var menu = "notes-editor-options";
        var close = nativeAction("notes", menu, "button", "Close note options");
        var offer = AlphaNativeScreen.Offer.parse(notes, List.of(close), 1);
        assertEquals("Note options", offer.text());
        assertEquals(1, offer.actions().size());
        assertNull(AlphaNativeScreen.Offer.parse(sibling, List.of(close), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(close,
            nativeAction("notes", "notes-editor", "button", "Back")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(
            nativeAction("notes", menu, "field", "Close note options")), 1));
        for (String label : List.of("Ask Alpha", "Share", "Clear completed", "Delete", "Back", "More options")) {
            assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", menu, "button", label)), 1));
        }
        var analysis = "notes-editor-analysis";
        var dismiss = nativeAction("notes", analysis, "button", "Close note analysis");
        dismiss.getExtras().putString("text", "Private synthetic note analysis");
        var analysisOffer = AlphaNativeScreen.Offer.parse(notes, List.of(dismiss), 1);
        assertEquals("Note analysis", analysisOffer.text());
        assertEquals(1, analysisOffer.actions().size());
        assertNull(AlphaNativeScreen.Offer.parse(sibling, List.of(dismiss), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(close, dismiss), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(
            nativeAction("notes", analysis, "button", "Append to note")), 1));
    }

    @Test public void readsAndAdmitsOnlyNativePhoneContactDraftOpeners() throws Exception {
        var phone = new ComponentName("ai.alphacompute.native.phone", "ai.alphacompute.nativeapp.phone.PhoneActivity");
        var sibling = new ComponentName(phone.getPackageName(), "ai.alphacompute.nativeapp.phone.OtherActivity");
        var keypad = "phone-keypad";
        var recents = "phone-recents";
        var draft = "phone-new-contact";
        var add = nativeAction("phone", keypad, "button", "Add to contacts");
        var save = nativeAction("phone", recents, "button", "Save");
        var keys = new ArrayList<DirectAction>();
        for (String label : List.of("Recents", "Contacts", "Keypad", "0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "#", "Backspace")) {
            keys.add(nativeAction("phone", keypad, "button", label));
        }
        keys.add(add);
        var keypadOffer = AlphaNativeScreen.Offer.parse(phone, keys, 1);
        assertEquals(17, keypadOffer.actions().size());
        assertTrue(keypadOffer.summary().contains("Add to contacts"));
        var recentsOffer = AlphaNativeScreen.Offer.parse(phone, List.of(save), 1);
        assertEquals("Visible controls include Save.", recentsOffer.summary());
        var expand = nativeAction("phone", recents, "button", "Expand recent call in position 1");
        var collapse = nativeAction("phone", recents, "button", "Collapse recent call in position 60");
        var positions = AlphaNativeScreen.Offer.parse(phone, List.of(save, expand, collapse), 1);
        assertEquals(3, positions.actions().size());
        assertTrue(positions.summary().contains("Expand recent call in position 1"));
        assertTrue(positions.summary().contains("Collapse recent call in position 60"));
        for (String label : List.of("Expand recent call in position 0", "Expand recent call in position 01",
            "Expand recent call in position 61", "Collapse recent call in position 60 private", "Expand recent call in position 1 ")) {
            assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", recents, "button", label)), 1));
        }
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(expand, nativeAction("phone", recents, "button", "Collapse recent call in position 1")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(collapse, nativeAction("phone", recents, "button", "Collapse recent call in position 2")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", keypad, "button", "Expand recent call in position 1")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", recents, "field", "Expand recent call in position 1")), 1));
        var privatePosition = nativeAction("phone", recents, "button", "Expand recent call in position 1");
        privatePosition.getExtras().putString("value", "Private call identity");
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(privatePosition), 1));
        var contact = nativeAction("phone", "phone-contacts", "button", "Open contact in position 1");
        var favorite = nativeAction("phone", "phone-contacts", "button", "Open favorite contact in position 1");
        var contactPositions = AlphaNativeScreen.Offer.parse(phone, List.of(contact, favorite), 1);
        assertEquals(2, contactPositions.actions().size());
        assertTrue(contactPositions.summary().contains("Open favorite contact in position 1"));
        assertNotNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", "phone-contacts", "button", "Open favorite contact in position 60")), 1));
        for (String label : List.of("Open contact in position 0", "Open contact in position 01", "Open favorite contact in position 61",
            "Open favorite contact in position 1 private", "Open contact in position 1 ")) {
            assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", "phone-contacts", "button", label)), 1));
        }
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(contact, contact), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", "phone-contacts", "field", "Open contact in position 1")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", recents, "button", "Open favorite contact in position 1")), 1));
        var privateContact = nativeAction("phone", "phone-contacts", "button", "Open contact in position 1");
        privateContact.getExtras().putString("text", "Private contact identity");
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(privateContact), 1));
        for (var opener : List.of(add, save, expand, collapse, contact, favorite)) {
            assertNull(AlphaNativeScreen.Offer.parse(sibling, List.of(opener), 1));
            assertNull(AlphaNativeScreen.Offer.parse(new ComponentName("ai.alphacompute.phone", phone.getClassName()), List.of(opener), 1));
        }
        for (String layer : List.of(keypad, recents, draft)) {
            assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", layer, "button", "Call")), 1));
        }
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", recents, "button", "Add to contacts")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", keypad, "button", "Save")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", draft, "button", "Save")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", keypad, "field", "Add to contacts")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", recents, "field", "Save")), 1));

        var phoneField = nativeAction("phone", draft, "field", "Phone");
        var number = "+1 202-555-0148";
        phoneField.getExtras().putString("value", number);
        phoneField.getExtras().putString("text", number);
        var draftOffer = AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", draft, "field", "Name"), phoneField,
            nativeAction("phone", draft, "field", "Label (optional)"), nativeAction("phone", draft, "button", "Cancel")), 2);
        assertEquals("New contact", draftOffer.text());
        assertEquals(4, draftOffer.actions().size());
        assertFalse(draftOffer.summary().contains(number));
        JSONObject observation = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, draftOffer));
        assertFalse(observation.toString().contains(number));
        var describedPhone = observation.getJSONObject("screen").getJSONArray("controls").getJSONObject(1);
        assertEquals("Phone", describedPhone.getString("label"));
        assertFalse(describedPhone.has("value"));
    }

    @Test public void readsOnlyFixedPositionsForTheSignedNativeMessagesList() throws Exception {
        var messages = new ComponentName("ai.alphacompute.native.messages", "ai.alphacompute.nativeapp.messages.MessagesActivity");
        String list = "messages-list";
        String position = "Open conversation in position 1";
        var opener = nativeAction("messages", list, "button", position);
        var offer = AlphaNativeScreen.Offer.parse(messages, List.of(
            nativeAction("messages", list, "field", "Search messages"), opener,
            nativeAction("messages", list, "button", "Open conversation in position 60")), 1);
        assertNotNull(offer);
        JSONObject observation = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, offer));
        var control = observation.getJSONObject("screen").getJSONArray("controls").getJSONObject(1);
        assertEquals(position, control.getString("label"));
        assertEquals("button", control.getString("role"));
        assertFalse(control.has("value"));
        assertFalse(control.has("consequence"));
        for (String label : List.of("Open conversation in position 0", "Open conversation in position 01",
            "Open conversation in position 61", "Open conversation in position 1 ", "Open conversation in position 1 private")) {
            assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(nativeAction("messages", list, "button", label)), 1));
        }
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(opener, opener), 1));
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(nativeAction("messages", list, "field", position)), 1));
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(nativeAction("messages", "messages-thread", "button", position)), 1));
        assertNull(AlphaNativeScreen.Offer.parse(new ComponentName("ai.alphacompute.messages", messages.getClassName()), List.of(opener), 1));
        opener.getExtras().putString("text", "Private sender and message");
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(opener), 1));

        String thread = "messages-thread";
        var opened = AlphaNativeScreen.Offer.parse(messages, List.of(
            nativeAction("messages", thread, "button", "Back"), nativeAction("messages", thread, "button", "Attach"),
            nativeAction("messages", thread, "field", "Text message")), 2);
        assertNotNull(opened);
        JSONObject openedObservation = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, opened));
        var openedControls = openedObservation.getJSONObject("screen").getJSONArray("controls");
        assertEquals("destructive", openedControls.getJSONObject(0).getString("consequence"));
        assertFalse(openedControls.getJSONObject(1).has("consequence"));
        assertEquals("destructive", openedControls.getJSONObject(2).getString("consequence"));
        var back = AlphaNativeScreen.Operation.parse(new JSONObject().put("lease", "00000000-0000-4000-8000-000000000001")
            .put("role", "button").put("label", "Back"));
        assertNotNull(back);
        assertEquals("Press “Back”", back.draftReviewTitle());
        assertEquals("Messages\n\nGoing back can discard the current unsent reply.", back.draftReviewDetail("messages", thread));
    }

    private static DirectAction nativeAction(String view, String layer, String role, String label) {
        Bundle extras = new Bundle();
        extras.putString("protocol", "ai.alphacompute.screen.v1");
        extras.putString("view", view);
        extras.putString("layer", layer);
        extras.putLong("revision", 1);
        extras.putString("role", role);
        extras.putString("label", label);
        return new DirectAction.Builder(layer + ":" + label).setExtras(extras).build();
    }

    @Test public void keepsOnlyTheExactAssistantVoiceFallbackControlsLocal() {
        var assistant = new ComponentName("ai.alphacompute.native.assistant", "ai.alphacompute.nativeapp.assistant.AssistantActivity");
        var wrong = new ComponentName(assistant.getPackageName(), "ai.alphacompute.nativeapp.assistant.OtherActivity");
        var fallback = "assistant-voice-fallback";
        var command = AlphaNativeScreen.AssistantCommand.parse("Press Close voice input");
        assertEquals(fallback, command.layer());
        assertEquals("", AlphaNativeScreen.AssistantCommand.parse("Describe the screen").layer());
        assertEquals("", AlphaNativeScreen.AssistantCommand.parse("What do you see on screen?").layer());
        assertEquals("", AlphaNativeScreen.AssistantCommand.parse("What controls are visible right now?").layer());
        assertEquals("", AlphaNativeScreen.AssistantCommand.parse("What do you see?").layer());
        assertEquals("", AlphaNativeScreen.AssistantCommand.parse("Look at my screen").layer());
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Describe the screen door"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("What do you see on screen and where am I?"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press Stop listening"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press Send message"));
        var close = nativeAction("assistant", fallback, "button", "Close voice input");
        var prompt = nativeAction("assistant", fallback, "field", "Voice prompt");
        String privateDraft = "  private voice prompt fixture\n";
        prompt.getExtras().putString("value", privateDraft);
        prompt.getExtras().putString("text", privateDraft);
        var fill = (AlphaNativeScreen.AssistantFill) AlphaNativeScreen.AssistantCommand.parse(
            "Fill Voice prompt in the Assistant app with " + privateDraft);
        assertEquals(fallback, fill.layer());
        assertEquals(privateDraft, fill.value());
        assertTrue(fill.valid());
        assertFalse(((AlphaNativeScreen.AssistantFill) AlphaNativeScreen.AssistantCommand.parse(
            "Fill Voice prompt in the Assistant app with")).valid());
        assertEquals("assistant-chat", AlphaNativeScreen.AssistantCommand.parse("Fill Message Alpha in the Assistant app with draft").layer());
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Fill Voice prompt with draft"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press Voice prompt"));
        var offer = AlphaNativeScreen.Offer.parse(assistant, List.of(close, prompt), 1);
        assertEquals(2, offer.actions().size());
        assertTrue(offer.actions().containsKey(command.control()));
        assertTrue(offer.actions().containsKey(fill.control()));
        assertEquals("Visible controls include Close voice input, Voice prompt.", offer.summary());
        assertEquals("Visible controls include Voice prompt.", AlphaNativeScreen.Offer.parse(assistant, List.of(prompt), 1).summary());
        assertNull(AlphaNativeScreen.Offer.parse(wrong, List.of(close, prompt), 1));
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", "assistant-chat", "field", "Voice prompt")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", fallback, "button", "Voice prompt")), 1));
        for (String label : List.of("Stop listening", "Send message", "Send voice turn", "Runtime status")) {
            assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", fallback, "button", label)), 1));
        }
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(
            nativeAction("assistant", fallback, "field", "Message Alpha")), 1));
    }

    @Test public void admitsAssistantNewOnlyAsTheExactDrawnDrawerButton() {
        var assistant = new ComponentName("ai.alphacompute.native.assistant", "ai.alphacompute.nativeapp.assistant.AssistantActivity");
        var wrong = new ComponentName(assistant.getPackageName(), "ai.alphacompute.nativeapp.assistant.OtherActivity");
        var drawer = "assistant-threads";
        var command = AlphaNativeScreen.AssistantCommand.parse("Press New");
        assertEquals(drawer, command.layer());
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press New thread"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press New and send a message"));
        var close = nativeAction("assistant", drawer, "button", "Close threads");
        var create = nativeAction("assistant", drawer, "button", "New");
        var offer = AlphaNativeScreen.Offer.parse(assistant, List.of(close, create), 1);
        assertTrue(offer.actions().containsKey(command.control()));
        assertEquals("Visible controls include Close threads, New.", offer.summary());
        assertFalse(AlphaNativeScreen.Offer.parse(assistant, List.of(close), 1).actions().containsKey(command.control()));
        assertNull(AlphaNativeScreen.Offer.parse(wrong, List.of(close, create), 1));
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", "assistant-chat", "button", "New")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", drawer, "field", "New")), 1));
    }

    private static void assertDecisionTarget(View target) {
        int minimum = Math.round(48 * target.getResources().getDisplayMetrics().density);
        assertTrue(target instanceof android.widget.Button);
        assertTrue(target.isFocusable());
        assertTrue(target.getMinimumHeight() >= minimum);
        assertTrue(target.getFilterTouchesWhenObscured());
    }

    @Test public void staleLeaseTargetsCannotApproveOrDismissTheReplacementRequest() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host = activity.get();
            var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host));
            View root = callInstanceMethod(overlay, "buildRootHierarchy", from(Context.class, host));
            host.setContentView(root);
            setField(overlay, "rootView", root);
            callInstanceMethod(overlay, "setMode", from(AlphaFloatingOverlayController.Mode.class, AlphaFloatingOverlayController.Mode.SHEET));
            overlay.setSeeScreenEnabledForTest(true);
            var screen = new AlphaOverlayChatClient.ScreenSnapshot("app.site", "Site", null, false, false, "", 1, 42);
            overlay.setCapturedScreenForTest(screen);
            var first = new AlphaOverlayChatClient.LeaseConsent(
                new AlphaOverlayChatClient.LeaseRequest("app.site", 1L, "ui_click"), 7L, screen, () -> true, null);
            var second = new AlphaOverlayChatClient.LeaseConsent(
                new AlphaOverlayChatClient.LeaseRequest("app.site", 2L, "ui_click"), 7L, screen, () -> true, null);
            root.setVisibility(View.VISIBLE);
            overlay.onLeaseRequested(first, "Site");
            shadowOf(Looper.getMainLooper()).idle();
            View staleAllow = getField(overlay, "leaseAllowButton");
            View staleDeny = getField(overlay, "leaseDenyButton");
            assertDecisionTarget(staleAllow);
            assertDecisionTarget(staleDeny);
            assertTrue(staleAllow.getContentDescription().toString().contains("6 steps in Site"));
            overlay.onLeaseRequested(second, "Site");
            shadowOf(Looper.getMainLooper()).idle();
            staleAllow.performClick();
            staleDeny.performClick();
            assertTrue(getField(overlay, "pendingLease") == second);
            assertFalse(Boolean.TRUE.equals(getField(overlay, "approvingLease")));
            setField(overlay, "approvingLease", true);
            overlay.onLeaseRequested(first, "Site");
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(getField(overlay, "pendingLease") == second);
            setField(overlay, "approvingLease", false);
            overlay.setCapturedScreenForTest(null);
            View activeAllow = getField(overlay, "leaseAllowButton");
            activeAllow.performClick();
            assertNull(getField(overlay, "pendingLease"));
            assertFalse(Boolean.TRUE.equals(getField(overlay, "approvingLease")));
        }
    }

    @Test public void presentsACoreScreenReviewAheadOfAVisibleProposal() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host = activity.get();
            var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host));
            View root = callInstanceMethod(overlay, "buildRootHierarchy", from(Context.class, host));
            host.setContentView(root);
            setField(overlay, "rootView", root);
            var session = new AlphaVoiceInteractionSession(host, new AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool(host));
            setField(overlay, "coreAssistVisit", session.new CoreAssistVisit());
            callInstanceMethod(overlay, "setMode", from(AlphaFloatingOverlayController.Mode.class, AlphaFloatingOverlayController.Mode.SHEET));
            overlay.setSeeScreenEnabledForTest(true);
            LinearLayout messages = getField(overlay, "messagesList");
            var proposalChoices = new ArrayList<Boolean>();
            var screenChoices = new ArrayList<Boolean>();

            overlay.onTrackedProposalReview("slack-1", "slack", "Send to Slack?", "Synthetic", "Send", "Cancel", proposalChoices::add);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals("Send to Slack?", messageText(messages.getChildAt(messages.getChildCount() - 1)));

            LinearLayout oldCard = getField(overlay, "screenReviewRow");
            LinearLayout oldActions = (LinearLayout) oldCard.getChildAt(oldCard.getChildCount() - 1);
            View oldDecline = oldActions.getChildAt(0);
            View oldApprove = oldActions.getChildAt(1);
            assertDecisionTarget(oldDecline);
            assertDecisionTarget(oldApprove);

            overlay.onScreenReview("Press Done?", "Synthetic", screenChoices::add);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals("Press Done?", messageText(messages.getChildAt(messages.getChildCount() - 1)));
            assertTrue(Boolean.TRUE.equals(getField(overlay, "pendingScreenReviewRequiresCoreVisit")));
            assertTrue(proposalChoices.isEmpty());

            oldApprove.performClick();
            oldDecline.performClick();
            assertTrue(screenChoices.isEmpty());
            callInstanceMethod(overlay, "finishScreenReview", from(boolean.class, true));
            assertEquals(List.of(true), screenChoices);
            assertEquals("Send to Slack?", messageText(messages.getChildAt(messages.getChildCount() - 1)));
            assertEquals("slack-1", getField(overlay, "pendingReviewId"));
            oldApprove.performClick();
            assertTrue(proposalChoices.isEmpty());

            callInstanceMethod(overlay, "finishScreenReview", from(boolean.class, false));
            assertEquals(List.of(false), proposalChoices);
        }
    }

    @Test public void keepsAnExplicitAssistantDraftLocalWhenTheAppIsUnavailable() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host = activity.get();
            var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host));
            View root = callInstanceMethod(overlay, "buildRootHierarchy", from(Context.class, host));
            host.setContentView(root);
            setField(overlay, "rootView", root);
            callInstanceMethod(overlay, "setMode", from(AlphaFloatingOverlayController.Mode.class, AlphaFloatingOverlayController.Mode.SHEET));

            overlay.setSeeScreenEnabledForTest(true);
            EditText composer = root.findViewById(R.id.alpha_overlay_input);
            View send = root.findViewById(R.id.alpha_overlay_send);
            LinearLayout messages = getField(overlay, "messagesList");
            for (String label : List.of("Message Alpha", "Voice prompt")) {
                int before = messages.getChildCount();
                composer.setText("  Fill " + label + " in the Assistant app with private fixture ");
                assertTrue(send.performClick());
                assertEquals("", composer.getText().toString());
                assertEquals(before + 1, messages.getChildCount());
                assertEquals("Open the Assistant app and ask from there to fill its draft.",
                    messageText(messages.getChildAt(before)));
                assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
            }
        }
    }

    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    @Test public void keepsTheLiteralInTheMountedComposerWithoutStartingATurn() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host = activity.get();
            Settings.Global.putFloat(host.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
            var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host));
            View root = callInstanceMethod(overlay, "buildRootHierarchy", from(Context.class, host));
            host.setContentView(root);
            setField(overlay, "rootView", root);
            var session = new AlphaVoiceInteractionSession(host, new AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool(host));
            var visit = session.new CoreAssistVisit();
            setField(session, "coreAssistVisit", visit);
            setField(overlay, "coreAssistVisit", visit);
            callInstanceMethod(overlay, "setMode", from(AlphaFloatingOverlayController.Mode.class, AlphaFloatingOverlayController.Mode.SHEET));
            setField(overlay, "accessibilityHost", new AlphaAccessibilityService());
            overlay.onForegroundWindowChanged("com.example.foreground", "com.example.foreground.MainActivity", false, false);
            shadowOf(Looper.getMainLooper()).idle();

            overlay.setSeeScreenEnabledForTest(true);
            EditText composer = root.findViewById(R.id.alpha_overlay_input);
            View send = root.findViewById(R.id.alpha_overlay_send);
            TextView privacyBadge = root.findViewById(R.id.alpha_overlay_privacy_badge);
            LinearLayout messages = getField(overlay, "messagesList");
            assertTrue(composer.isAttachedToWindow() && composer.isShown());
            assertEquals("Message Alpha", composer.getContentDescription());
            var watched = new AtomicReference<String>();
            composer.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable text) { watched.set(text.toString()); }
            });
            String literal = "  Core fixture café  ";
            composer.setText("Fill Message Alpha with " + literal);
            assertTrue(send.performClick());
            assertEquals(literal, composer.getText().toString());
            assertEquals(literal, watched.get());
            assertEquals(literal.length(), composer.getSelectionStart());
            assertEquals(1, messages.getChildCount());
            assertEquals("Filled Message Alpha.", messageText(messages.getChildAt(0)));
            assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));

            overlay.setSeeScreenEnabledForTest(false);
            String protectedCommand = "Fill Message Alpha with local fixture when hidden";
            composer.setText(protectedCommand);
            assertTrue(send.performClick());
            assertEquals(protectedCommand, composer.getText().toString());
            assertEquals(1, messages.getChildCount());
            assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));

            overlay.setSeeScreenEnabledForTest(true);
            setField(session, "coreAssistVisit", null);
            String staleCommand = "Fill Message Alpha with stale local fixture";
            composer.setText(staleCommand);
            assertTrue(send.performClick());
            assertEquals(staleCommand, composer.getText().toString());
            assertEquals(1, messages.getChildCount());
            assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));

            View hide = getField(overlay, "hideSheetControl");
            assertTrue(hide.performClick());
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2));
            assertFalse(composer.isShown());
            overlay.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, null);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(composer.isAttachedToWindow() && composer.isShown());
            assertEquals(View.GONE, privacyBadge.getVisibility());
            overlay.setSeeScreenEnabledForTest(true);
            String fallbackLiteral = "Local draft while the app screen is hidden";
            composer.setText("Fill Message Alpha with " + fallbackLiteral);
            assertTrue(send.performClick());
            assertEquals(fallbackLiteral, composer.getText().toString());
            assertEquals(fallbackLiteral, watched.get());
            assertEquals(2, messages.getChildCount());
            assertEquals("Filled Message Alpha.", messageText(messages.getChildAt(1)));
            assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));

            overlay.setSeeScreenEnabledForTest(false);
            composer.setText(protectedCommand);
            assertTrue(send.performClick());
            assertEquals(protectedCommand, composer.getText().toString());
            assertEquals(2, messages.getChildCount());
            overlay.setSeeScreenEnabledForTest(true);

            AlphaOverlayChatClient initialClient = getField(overlay, "chatClient");
            initialClient.close();
            var recognized = new ArrayList<Consumer<JSONObject>>();
            var voiceCalls = new ArrayList<String>();
            var permissionDenied = new AtomicBoolean();
            try (var speech = new AlphaOverlayChatClient(host, overlay, (plugin, method, id, options, resolve, reject) -> {
                voiceCalls.add(method);
                switch (method) {
                    case "startRecording" -> {
                        if (permissionDenied.get()) reject.accept("permission-denied", "Microphone permission denied.");
                        else resolve.accept(new JSONObject(Map.of("recordingId", id)));
                    }
                    case "stopRecording" -> resolve.accept(new JSONObject());
                    case "transcribeLocalRecording" -> recognized.add(resolve);
                    case "cancelRecording", "discardRecording" -> resolve.accept(new JSONObject());
                }
                return true;
            })) {
                setField(overlay, "chatClient", speech);
                TextView voiceStatus = getField(overlay, "voiceStatusView");
                View sheetVoiceBar = getField(overlay, "sheetVoiceBar");
                String dictation = "Press Voice dictation";
                composer.setText(dictation);
                send.setEnabled(false);
                assertFalse(send.isEnabled());
                send.performClick();
                assertEquals(dictation, composer.getText().toString());
                assertTrue(voiceCalls.isEmpty());

                send.setEnabled(true);
                permissionDenied.set(true);
                assertTrue(send.performClick());
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals("", composer.getText().toString());
                assertEquals("Microphone permission denied.", voiceStatus.getText().toString());
                assertEquals(List.of("startRecording"), voiceCalls);
                assertEquals(2, messages.getChildCount());

                permissionDenied.set(false);
                composer.setText(dictation);
                assertTrue(send.performClick());
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals("", composer.getText().toString());
                assertEquals(View.VISIBLE, sheetVoiceBar.getVisibility());
                callInstanceMethod(overlay, "toggleCurrentVoice");
                shadowOf(Looper.getMainLooper()).idle();
                recognized.get(0).accept(new JSONObject(Map.of("text", "What controls are on the Ask Alpha sheet?")));
                assertEquals("", composer.getText().toString());
                assertEquals(4, messages.getChildCount());
                assertTrue(messageText(messages.getChildAt(3)).contains("Message Alpha"));

                callInstanceMethod(overlay, "toggleCurrentVoice");
                callInstanceMethod(overlay, "toggleCurrentVoice");
                assertTrue(hide.performClick());
                assertFalse(composer.isShown());
                recognized.get(1).accept(new JSONObject(Map.of("text", "What controls are on the Ask Alpha sheet?")));
                assertTrue(composer.isShown());
                assertEquals(6, messages.getChildCount());
                assertTrue(messageText(messages.getChildAt(5)).contains("Message Alpha"));
                assertTrue(hide.performClick());
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2));
                assertFalse(composer.isShown());

                View talk = root.findViewById(R.id.alpha_overlay_mic);
                View pillWaveform = root.findViewById(R.id.alpha_overlay_waveform);
                View dockStop = root.findViewById(R.id.alpha_overlay_cancel_control);
                assertTrue(talk.performClick());
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(AlphaFloatingOverlayController.Mode.VOICE_ACTIVE, overlay.currentMode());
                assertTrue(pillWaveform.isShown());
                assertFalse(sheetVoiceBar.isShown());
                assertTrue(dockStop.performClick());
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(AlphaFloatingOverlayController.Mode.PILL, overlay.currentMode());

                overlay.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.TALK, null);
                shadowOf(Looper.getMainLooper()).idle();
                assertTrue(sheetVoiceBar.isShown());
                callInstanceMethod(overlay, "toggleCurrentVoice");
                shadowOf(Looper.getMainLooper()).idle();
                recognized.get(1).accept(new JSONObject(Map.of("text", "Hide Ask Alpha")));
                assertTrue(sheetVoiceBar.isShown());
                assertEquals("", composer.getText().toString());

                recognized.get(2).accept(new JSONObject(Map.of("text", "What controls are on the Ask Alpha sheet?")));
                assertTrue(messageText(messages.getChildAt(7)).contains("Message Alpha"));
                assertEquals("", composer.getText().toString());
                callInstanceMethod(overlay, "toggleCurrentVoice");
                callInstanceMethod(overlay, "toggleCurrentVoice");
                String exactDraft = "  Typed  draft\n\t";
                composer.setText(exactDraft);
                recognized.get(3).accept(new JSONObject(Map.of("text", "Hide Ask Alpha")));
                assertTrue(composer.isShown());
                assertEquals(exactDraft + "Hide Ask Alpha", composer.getText().toString());
                assertEquals(8, messages.getChildCount());

                int nextCall = voiceCalls.size();
                composer.setText(dictation);
                assertTrue(send.performClick());
                callInstanceMethod(overlay, "toggleCurrentVoice");
                assertEquals(List.of("startRecording", "stopRecording", "transcribeLocalRecording"),
                    voiceCalls.subList(nextCall, voiceCalls.size()));
                recognized.get(4).accept(new JSONObject(Map.of("text", "Hide Ask Alpha")));
                assertFalse(composer.isShown());
                assertEquals("", composer.getText().toString());
                assertEquals(8, messages.getChildCount());
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2));
                overlay.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, null);
                shadowOf(Looper.getMainLooper()).idle();
                assertTrue(composer.isShown());

                callInstanceMethod(overlay, "toggleCurrentVoice");
                callInstanceMethod(overlay, "toggleCurrentVoice");
                int afterRecognition = voiceCalls.size();
                recognized.get(5).accept(new JSONObject(Map.of("text", dictation)));
                assertEquals(dictation, composer.getText().toString());
                assertEquals(List.of("discardRecording"), voiceCalls.subList(afterRecognition, voiceCalls.size()));
                assertEquals(8, messages.getChildCount());
                assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));

                composer.setText("Owner's unsent draft");
                shadowOf(Looper.getMainLooper()).idle();
                String originalVoiceStatus = voiceStatus.getText().toString();
                int originalVoiceCalls = voiceCalls.size();
                overlay.continueVoiceFromHandoff("native-assistant", "", "", false, () -> true);
                shadowOf(Looper.getMainLooper()).idle();
                if (!BuildConfig.ALPHA_CORE_HEADLESS) {
                    assertEquals(originalVoiceStatus, voiceStatus.getText().toString());
                    assertEquals(originalVoiceCalls, voiceCalls.size());
                    assertTrue(composer.isShown());
                    assertEquals("Owner's unsent draft", composer.getText().toString());
                    return;
                }
                assertEquals(View.VISIBLE, sheetVoiceBar.getVisibility());
                assertTrue(hide.performClick());
                shadowOf(Looper.getMainLooper()).idle();
                assertFalse(composer.isShown());
                assertEquals(AlphaFloatingOverlayController.Mode.VOICE_ACTIVE, overlay.currentMode());
                assertEquals("Finish recording", talk.getContentDescription());
                assertTrue(talk.performClick());
                assertEquals(7, recognized.size());
                recognized.get(6).accept(new JSONObject(Map.of("text", "Hide Ask Alpha")));
                assertEquals("Owner's unsent draft Hide Ask Alpha", composer.getText().toString());
                assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
                var staleReview = new java.util.concurrent.atomic.AtomicReference<Boolean>();
                overlay.onScreenReview("old queued review", "private action", staleReview::set);
                overlay.onVoiceTranscript("old queued voice");
                overlay.expandFromAssist("old queued draft", AlphaFloatingOverlayController.PillAction.OPEN, null);
                overlay.onResidentChanged();
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(Boolean.FALSE, staleReview.get());
                assertEquals("", composer.getText().toString());
                assertEquals(0, messages.getChildCount());
                assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
            }
        }
    }

    private static String messageText(View view) {
        if (view instanceof TextView text) return String.valueOf(text.getText());
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                String nested = messageText(group.getChildAt(i));
                if (!nested.isEmpty()) return nested;
            }
        }
        return "";
    }
}

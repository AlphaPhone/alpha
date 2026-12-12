package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaEventCallback;
import ai.alphacompute.ipc.IAlphaPlatformBroker;
import android.content.Intent;
import android.os.Looper;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaBrokerSpeechTest {
    private static final String CLOUD = "ElizaCloudSpeech";
    private static final String LOCAL = "AlphaVoiceCloud";

    private static class Listener extends IAlphaEventCallback.Stub {
        final List<String> seen = new ArrayList<>();

        @Override public void onEvent(String name, long index, String json) {
            assertEquals("speechEvent", name);
            seen.add(json);
        }

        @Override public void onEnd(String name, String kind, String failCode) {}
    }

    private static AlphaBrokerSpeech endpoint(int uid, String pkg, AtomicInteger epoch) {
        return new AlphaBrokerSpeech(new AlphaBrokerSpeech.Client(uid, pkg), () -> {
            int admitted = epoch.get();
            return () -> admitted > 0 && epoch.get() == admitted;
        });
    }

    @Test public void overlappingCallsNeverShareObserversInlineEventsOrPlaybackStatusAcrossApps() throws Exception {
        var epoch = new AtomicInteger(1);
        try (var first = endpoint(12001, "one", epoch); var second = endpoint(12002, "two", epoch)) {
            var a = new Listener();
            var b = new Listener();
            first.register(a);
            second.register(b);
            var source = first.open();
            try (var local = source.capture(LOCAL); var cloud = source.capture(CLOUD);
                    var sibling = second.open().capture(CLOUD)) {
                source.emit(CLOUD, "playbackStopped", new JSONObject().put("text", "private speech"));
                assertEquals(1, a.seen.size());
                assertTrue(a.seen.get(0).contains("private speech"));
                assertTrue(b.seen.isEmpty());
                var reply = new JSONObject(cloud.reply(null));
                assertTrue(reply.getBoolean("playbackStopped"));
                assertEquals("private speech", reply.getJSONArray("events").getJSONObject(0).getJSONObject("payload").getString("text"));
                for (var capture : List.of(local, sibling)) {
                    var untouched = new JSONObject(capture.reply(null));
                    assertFalse(untouched.has("events"));
                    assertFalse(untouched.has("playbackStopped"));
                }
            }
        }
    }

    @Test public void ownerChangeOrLockRetiresOldResponsesAndCallbacksEvenAfterUnlock() throws Exception {
        var epoch = new AtomicInteger(1);
        try (var client = endpoint(12001, "one", epoch)) {
            var listener = new Listener();
            client.register(listener);
            var old = client.open();
            try (var call = old.capture(LOCAL)) {
                old.emit(LOCAL, "level", null);
                epoch.set(2);
                old.emit(LOCAL, "transcript", new JSONObject().put("text", "stale"));
                assertNull(call.reply(new JSONObject().put("text", "stale")));
                var replacement = client.open();
                epoch.set(0);
                replacement.emit(LOCAL, "transcript", new JSONObject().put("text", "locked"));
                assertNull(client.open());
                epoch.set(2);
                replacement.emit(LOCAL, "transcript", new JSONObject().put("text", "retired"));
                client.open().emit(CLOUD, "ready", null);
                assertEquals(2, listener.seen.size());
                assertTrue(listener.seen.get(1).contains("ready"));
            }
        }
    }

    @Test public void screenOffAndProfileExitReleaseWaitersWhileOverlappingActivitiesKeepTheirVisit() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        try (var client = endpoint(12001, "one", new AtomicInteger(1));
             var subscription = AlphaBrokerSpeech.observeLock(app, client::retire)) {
            var listener = new Listener();
            client.register(listener);
            for (var action : List.of(Intent.ACTION_SCREEN_OFF, Intent.ACTION_USER_BACKGROUND)) {
                var visit = client.open();
                try (var capture = visit.capture(CLOUD)) {
                    var otherActivity = new Listener();
                    client.register(otherActivity);
                    client.unregister(otherActivity);
                    assertEquals(visit, client.open());
                    assertTrue(visit.current());
                    assertFalse(capture.response.isDone());
                    app.sendBroadcast(new Intent(action));
                    Shadows.shadowOf(Looper.getMainLooper()).idle();
                    assertTrue(capture.response.isDone());
                    assertNull(capture.response.getNow("pending"));
                    assertFalse(visit.current());
                    visit.emit(CLOUD, "late", null);
                    assertNull(visit.capture(CLOUD));
                }
            }
            client.open().emit(CLOUD, "fresh", null);
            assertEquals(1, listener.seen.size());
            assertTrue(listener.seen.get(0).contains("fresh"));
        }
    }

    @Test public void revokedAuthorityCannotReachTheNextCallbackInTheSameBroadcast() {
        var epoch = new AtomicInteger(1);
        try (var client = endpoint(12001, "one", epoch)) {
            var received = new AtomicInteger();
            for (int index = 0; index < 2; index++) {
                client.register(new Listener() {
                    @Override public void onEvent(String name, long eventIndex, String json) {
                        received.incrementAndGet();
                        epoch.incrementAndGet();
                    }
                });
            }
            client.open().emit(CLOUD, "ready", null);
            assertEquals(1, received.get());
        }
    }

    @Test public void callbackCanReenterAndTheLastObserverRetiresItsHost() {
        var client = endpoint(12001, "one", new AtomicInteger(1));
        var visit = client.open();
        Listener listener = new Listener() {
            @Override public void onEvent(String name, long index, String json) {
                super.onEvent(name, index, json);
                if (seen.size() == 1) visit.emit(CLOUD, "level", null);
            }
        };
        client.register(listener);
        visit.emit(CLOUD, "ready", null);
        assertEquals(2, listener.seen.size());
        client.unregister(listener);
        assertFalse(visit.current());
        client.close();
        assertNull(client.open());
    }

    @Test public void binderRequiresAnUnambiguousSignedClientInTheCurrentUser() throws Exception {
        var packages = Shadows.shadowOf(RuntimeEnvironment.getApplication().getPackageManager());
        var core = new PackageInfo();
        core.packageName = AlphaIpcContract.CORE_PACKAGE;
        core.applicationInfo = new ApplicationInfo();
        core.applicationInfo.packageName = core.packageName;
        core.signatures = new Signature[] {new Signature(new byte[] {1, 2, 3})};
        core.signingInfo = new SigningInfo();
        Shadows.shadowOf(core.signingInfo).setSignatures(core.signatures);
        packages.installPackage(core);
        packages.setPackagesForUid(12001, core.packageName);
        packages.setPackagesForUid(12002, core.packageName, "other");
        packages.setPackagesForUid(112001, core.packageName);
        var service = Robolectric.buildService(AlphaPlatformBrokerService.class).get();
        var broker = IAlphaPlatformBroker.Stub.asInterface(service.onBind(new Intent(AlphaIpcContract.ACTION_PLATFORM_BROKER)));
        try {
            var listener = new Listener();
            ShadowBinder.setCallingUid(12001);
            broker.registerSpeechObserver(listener);
            broker.unregisterSpeechObserver(listener);
            for (int rejected : List.of(12002, 112001)) {
                ShadowBinder.setCallingUid(rejected);
                assertThrows(SecurityException.class, () -> broker.registerSpeechObserver(listener));
                assertThrows(SecurityException.class, () -> broker.corePluginCall(CLOUD, "startUnifiedVoice", "{}"));
            }
        } finally {
            ShadowBinder.reset();
            service.onDestroy();
        }
    }
}

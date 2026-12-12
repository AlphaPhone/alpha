// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
package ai.alphacompute.alphaphone.overlay;

import static ai.alphacompute.alphaphone.overlay.AlphaScreenContextActivity.Access;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.util.ReflectionHelpers.setStaticField;

import android.app.Application;
import android.content.Intent;
import android.os.Looper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 35)
public final class AlphaScreenContextActivityTest {
    public static final class Platform {
        int state = 1;
        boolean readable;
        Intent request = new Intent("android.app.voiceinteraction.action.REQUEST_READ_SCREEN_CONTEXT")
            .setPackage("com.android.permissioncontroller");
        int issued;

        public int getReadScreenContextRequestState() {
            if (state < 0) throw new SecurityException();
            return state;
        }

        public boolean canReadScreenContext() {
            return readable;
        }

        public Intent createRequestReadScreenContextIntent() {
            issued++;
            return request;
        }
    }

    @After public void release() {
        AlphaScreenContextActivity.cancel();
    }

    @Test public void olderAndroidWithoutTheAssistantGrantApiNeverStartsConsent() {
        var app = RuntimeEnvironment.getApplication();
        assertEquals(Access.HIDDEN, AlphaScreenContextActivity.access(app));
        assertFalse(AlphaScreenContextActivity.launch(app, () -> true, ignored -> {}));
        assertNull(Shadows.shadowOf(app).getNextStartedActivity());
        try (var host = Robolectric.buildActivity(AlphaScreenContextActivity.class).setup()) {
            assertTrue(host.get().isFinishing());
            assertNull(Shadows.shadowOf(host.get()).getNextStartedActivityForResult());
        }
    }

    @Test public void aRequestRequiresEligibleStateAndGrantRequiresBothPublicChecks() {
        assertEquals(Access.HIDDEN, AlphaScreenContextActivity.inspect(null));
        assertEquals(Access.HIDDEN, AlphaScreenContextActivity.inspect(new Object()));
        Platform platform = new Platform();
        for (int state : new int[] { -1, 0, 2, 5 }) {
            platform.state = state;
            assertNull(AlphaScreenContextActivity.consentIntent(platform));
            assertEquals(state == 2 ? Access.BLOCKED : Access.HIDDEN, AlphaScreenContextActivity.inspect(platform));
        }
        platform.readable = true;
        platform.state = 1;
        assertEquals(Access.HIDDEN, AlphaScreenContextActivity.inspect(platform));
        platform.state = 0;
        assertEquals(Access.GRANTED, AlphaScreenContextActivity.inspect(platform));
        assertNull(AlphaScreenContextActivity.consentIntent(platform));
        assertEquals(0, platform.issued);
    }

    @Test public void usesOnlyThePlatformProvidedPackagedConsentForAnActivityResult() {
        Platform platform = new Platform();
        assertEquals(Access.REQUESTABLE, AlphaScreenContextActivity.inspect(platform));
        assertSame(platform.request, AlphaScreenContextActivity.consentIntent(platform));
        Intent original = platform.request;
        for (Intent invalid : new Intent[] { null, new Intent(original).setPackage(null),
                new Intent(original).setAction(Intent.ACTION_VIEW),
                new Intent(original).setClassName("other", "Activity"),
                new Intent(original).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }) {
            platform.request = invalid;
            assertNull(AlphaScreenContextActivity.consentIntent(platform));
        }
    }

    @Test public void anOwnerGestureCanStartOnlyOnceAndCannotCrossAVisitOrOutliveTheLaunchWindow() {
        var owner = new AtomicBoolean(true);
        var replies = new ArrayList<Access>();
        var gesture = new AlphaScreenContextActivity.Request(owner::get, replies::add);
        setStaticField(AlphaScreenContextActivity.class, "pending", gesture);
        assertFalse(gesture.claim(gesture.token, true));
        assertFalse(gesture.claim("other", false));
        assertTrue(gesture.claim(gesture.token, false));
        assertFalse(gesture.claim(gesture.token, false));
        assertTrue(gesture.claim(gesture.token, true));
        owner.set(false);
        assertFalse(gesture.claim(gesture.token, true));
        gesture.complete(Access.GRANTED);
        owner.set(true);
        gesture.complete(Access.GRANTED);
        assertEquals(List.of(Access.HIDDEN), replies);

        var late = new AlphaScreenContextActivity.Request(owner::get, replies::add);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5));
        assertFalse(late.claim(late.token, false));
    }

    @Test public void expiryAndCancellationDiscardLateAnswersAndFreeTheNextGesture() {
        var replies = new ArrayList<Access>();
        var first = new AlphaScreenContextActivity.Request(() -> true, replies::add);
        setStaticField(AlphaScreenContextActivity.class, "pending", first);
        assertTrue(first.claim(first.token, false));
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2));
        first.complete(Access.GRANTED);
        var next = new AlphaScreenContextActivity.Request(() -> true, replies::add);
        setStaticField(AlphaScreenContextActivity.class, "pending", next);
        assertTrue(next.claim(next.token, false));
        first.complete(Access.GRANTED);
        AlphaScreenContextActivity.cancel();
        next.complete(Access.GRANTED);
        assertEquals(List.of(Access.HIDDEN, Access.HIDDEN), replies);
    }
}

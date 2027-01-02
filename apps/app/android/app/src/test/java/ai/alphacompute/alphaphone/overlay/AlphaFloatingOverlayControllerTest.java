// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static org.robolectric.util.ReflectionHelpers.callConstructor;
import static org.robolectric.util.ReflectionHelpers.callInstanceMethod;
import static org.robolectric.util.ReflectionHelpers.callStaticMethod;
import static org.robolectric.util.ReflectionHelpers.getField;
import static org.robolectric.util.ReflectionHelpers.getStaticField;
import static org.robolectric.util.ReflectionHelpers.setField;
import static org.robolectric.util.ReflectionHelpers.setStaticField;

import android.app.Activity;
import android.app.Application;
import android.app.DirectAction;
import android.app.assist.AssistContent;
import android.app.assist.AssistStructure;
import android.content.ComponentName;
import android.content.Context;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.service.voice.VoiceInteractionSession;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaIpcContract.ScreenRead;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.AlphaVoiceContinuation;
import ai.alphacompute.ipc.SuiteScreenObservation;
import android.os.Bundle;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import ai.alphacompute.control.AlphaAccessibilityService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowChoreographer;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 35)
public final class AlphaFloatingOverlayControllerTest {
    // spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
    @Test public void onlyCalendarMayCheckTheFocusedSheetAndOnlyForTheSameClearVisit() {
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
        shadowOf(app.getSystemService(android.os.UserManager.class)).setUserUnlocked(true);
        shadowOf(app.getSystemService(android.os.PowerManager.class)).setIsInteractive(true);
        var lock = shadowOf(app.getSystemService(android.app.KeyguardManager.class));
        lock.setKeyguardLocked(false);
        lock.setIsDeviceLocked(false);
        var overlay = new AlphaFloatingOverlayController(app, () -> null);
        try {
            setField(overlay, "foregroundConfirmed", true);
            setField(overlay, "assistantForegroundHidden", false);
            setField(overlay, "protectedForeground", false);
            setField(overlay, "sensitiveHidden", false);
            setField(overlay, "setupHidden", false);
            setField(overlay, "keyguardHidden", false);
            var id = new java.util.concurrent.atomic.AtomicInteger(1);
            var reads = new java.util.concurrent.atomic.AtomicInteger();
            var sheet = overlay.captureBrokerCalendarSheet(() -> {
                reads.incrementAndGet();
                return id.get();
            });
            assertFalse(overlay.captureBrokerDirectOpenSource().getAsBoolean());
            assertEquals(0, reads.get());
            assertTrue(sheet.getAsBoolean());
            assertEquals(1, reads.get());
            id.set(2);
            assertFalse(sheet.getAsBoolean());
            assertFalse(overlay.captureBrokerCalendarSheet(() -> -1).getAsBoolean());
            var changed = overlay.captureBrokerCalendarSheet(id::get);
            java.util.concurrent.atomic.AtomicLong visit = getField(overlay, "brokerForegroundVisit");
            visit.incrementAndGet();
            assertFalse(changed.getAsBoolean());
            var old = overlay.captureBrokerCalendarSheet(id::get);
            setField(overlay, "protectedForeground", true);
            assertFalse(old.getAsBoolean());
            var blocked = overlay.captureBrokerCalendarSheet(id::get);
            setField(overlay, "protectedForeground", false);
            assertFalse(blocked.getAsBoolean());
            var active = overlay.captureBrokerCalendarSheet(id::get);
            lock.setKeyguardLocked(true);
            assertFalse(active.getAsBoolean());
        } finally {
            lock.setKeyguardLocked(false);
            overlay.chatClientForTest().close();
        }
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    @Test public void calendarWindowMustRemainPresentAndKeepItsIdForTheWholeReview() {
        var id = new java.util.concurrent.atomic.AtomicInteger(41);
        var current = AlphaFloatingOverlayController.sameCalendarWindow(id::get);
        assertTrue(current.getAsBoolean());
        assertTrue(current.getAsBoolean());
        id.set(-1);
        assertFalse(current.getAsBoolean());
        assertFalse(AlphaFloatingOverlayController.sameCalendarWindow(id::get).getAsBoolean());
        id.set(41);
        assertFalse(current.getAsBoolean());
        var replacement = AlphaFloatingOverlayController.sameCalendarWindow(id::get);
        assertTrue(replacement.getAsBoolean());
        id.set(42);
        assertFalse(replacement.getAsBoolean());
        assertTrue(AlphaFloatingOverlayController.sameCalendarWindow(id::get).getAsBoolean());
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    @Test public void calendarReadsFollowTheSameSheetAndCannotInferAvailabilityFromAnUnconfirmedApp() {
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        var users = shadowOf(app.getSystemService(android.os.UserManager.class));
        users.setUserForeground(true);
        users.setUserUnlocked(true);
        users.setIsSystemUser(true);
        shadowOf(app.getSystemService(android.os.PowerManager.class)).setIsInteractive(true);
        var lock = shadowOf(app.getSystemService(android.app.KeyguardManager.class));
        lock.setKeyguardLocked(false);
        lock.setIsDeviceLocked(false);
        var overlay = new AlphaFloatingOverlayController(app, () -> null);
        try {
            setField(overlay, "foregroundConfirmed", true);
            setField(overlay, "assistantForegroundHidden", true);
            setField(overlay, "protectedForeground", false);
            setField(overlay, "sensitiveHidden", false);
            setField(overlay, "setupHidden", false);
            setField(overlay, "keyguardHidden", false);
            var assistant = overlay.captureBrokerCalendarRead(AlphaFloatingOverlayController.NATIVE_ASSISTANT_PACKAGE);
            assertTrue(assistant.current().getAsBoolean());
            assertFalse(assistant.availability().getAsBoolean());
            setField(overlay, "assistantForegroundHidden", false);
            assertFalse(assistant.current().getAsBoolean());
            assertNull(overlay.captureBrokerCalendarRead("ai.alphacompute.native.calendar"));
            var sheet = overlay.captureBrokerCalendarRead(AlphaFloatingOverlayController.NATIVE_OVERLAY_PACKAGE);
            assertTrue(sheet.current().getAsBoolean());
            assertFalse(sheet.availability().getAsBoolean());
            java.util.concurrent.atomic.AtomicLong visit = getField(overlay, "brokerForegroundVisit");
            visit.incrementAndGet();
            assertFalse(sheet.current().getAsBoolean());
            assertNull(overlay.captureCalendarRead());
            var root = new android.view.View(app);
            setField(overlay, "mode", AlphaFloatingOverlayController.Mode.SHEET);
            setField(overlay, "sheetPresentation", new Object());
            setField(overlay, "rootView", root);
            var core = overlay.captureCalendarRead();
            assertTrue(core.current().getAsBoolean());
            assertFalse(core.availability().getAsBoolean());
            root.setVisibility(android.view.View.INVISIBLE);
            assertFalse(core.current().getAsBoolean());
            root.setVisibility(android.view.View.VISIBLE);
            setField(overlay, "sheetPresentation", new Object());
            assertFalse(core.current().getAsBoolean());
            var next = overlay.captureCalendarRead();
            assertTrue(next.current().getAsBoolean());
            setField(overlay, "protectedForeground", true);
            assertFalse(next.current().getAsBoolean());
            assertNull(overlay.captureCalendarRead());
        } finally {
            overlay.chatClientForTest().close();
        }
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    @Test public void availabilityWorksOverSignedCalendarWithoutAccessibilityAndRetiresOnLeaveOrSensitivity() throws Exception {
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        var users = shadowOf(app.getSystemService(android.os.UserManager.class));
        users.setUserForeground(true);
        users.setUserUnlocked(true);
        users.setIsSystemUser(true);
        shadowOf(app.getSystemService(android.os.PowerManager.class)).setIsInteractive(true);
        var lock = shadowOf(app.getSystemService(android.app.KeyguardManager.class));
        lock.setKeyguardLocked(false);
        lock.setIsDeviceLocked(false);

        var packages = shadowOf(app.getPackageManager());
        var coreSig = new android.content.pm.Signature("30820122300d06092a864886f70d01010105000382010f00");
        var coreInfo = packages.getInternalMutablePackageInfo(app.getPackageName());
        coreInfo.signatures = new android.content.pm.Signature[] {coreSig};
        coreInfo.signingInfo = new android.content.pm.SigningInfo();
        shadowOf(coreInfo.signingInfo).setSignatures(coreInfo.signatures);
        packages.setPackagesForUid(android.os.Process.myUid(), app.getPackageName());

        String calendarPkg = "ai.alphacompute.native.calendar";
        String notesPkg = "ai.alphacompute.native.notes";
        int calendarUid = 20401;
        int notesUid = 20402;
        for (var entry : Map.of(calendarPkg, calendarUid, notesPkg, notesUid).entrySet()) {
            var info = new android.content.pm.PackageInfo();
            info.packageName = entry.getKey();
            info.applicationInfo = new android.content.pm.ApplicationInfo();
            info.applicationInfo.packageName = entry.getKey();
            info.applicationInfo.uid = entry.getValue();
            info.signatures = new android.content.pm.Signature[] {coreSig};
            info.signingInfo = new android.content.pm.SigningInfo();
            shadowOf(info.signingInfo).setSignatures(info.signatures);
            packages.installPackage(info);
            packages.setPackagesForUid(entry.getValue(), entry.getKey());
        }

        var registryHost = Robolectric.buildService(ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService.class).create();
        var serviceBinder = registryHost.get().onBind(new Intent(AlphaIpcContract.ACTION_CONTEXT_REGISTRY));
        var registry = ai.alphacompute.ipc.IAlphaContextRegistry.Stub.asInterface(new android.os.Binder() {
            @Override protected boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags)
                throws android.os.RemoteException {
                return serviceBinder.transact(code, data, reply, flags);
            }
        });
        var overlay = new AlphaFloatingOverlayController(app, () -> null);
        try {
            ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService.clearResident();
            assertNull(AlphaAccessibilityService.live());
            setField(overlay, "foregroundConfirmed", false);
            setField(overlay, "protectedForeground", false);
            setField(overlay, "sensitiveHidden", false);
            setField(overlay, "setupHidden", false);
            setField(overlay, "keyguardHidden", false);
            var root = new View(app);
            setField(overlay, "mode", AlphaFloatingOverlayController.Mode.SHEET);
            setField(overlay, "sheetPresentation", new Object());
            setField(overlay, "rootView", root);

            // Unconfirmed / empty registry cannot infer availability.
            var unconfirmed = overlay.captureCalendarRead();
            assertNotNull(unconfirmed);
            assertTrue(unconfirmed.current().getAsBoolean());
            assertFalse(unconfirmed.availability().getAsBoolean());

            // Unscoped publishContext cannot grant availability.
            org.robolectric.shadows.ShadowBinder.setCallingUid(calendarUid);
            registry.publishContext("calendar", "alpha://calendar/day", "{}", false, 30_000L);
            assertFalse(overlay.captureCalendarRead().availability().getAsBoolean());

            // Non-Calendar signed foreground app cannot grant availability.
            long nowNanos = SystemClock.elapsedRealtimeNanos();
            long tNotes = Math.max(1L, nowNanos - 20L);
            long t1 = tNotes + 5L;
            long t2 = t1 + 5L;
            org.robolectric.shadows.ShadowBinder.setCallingUid(notesUid);
            assertTrue(registry.publishForegroundContext(new android.os.Binder(), tNotes, "notes", "/", "{}", false, 30_000L));
            assertFalse(overlay.captureCalendarRead().availability().getAsBoolean());

            // Signed Calendar top-resumed non-sensitive visit admits availability without Accessibility.
            var calToken1 = new android.os.Binder();
            org.robolectric.shadows.ShadowBinder.setCallingUid(calendarUid);
            assertTrue(registry.publishForegroundContext(calToken1, t1, "calendar", "alpha://calendar/day", "{\"dayEventCount\":\"1\"}", false, 30_000L));
            var signed = overlay.captureCalendarRead();
            assertNotNull(signed);
            assertTrue(signed.current().getAsBoolean());
            assertTrue(signed.availability().getAsBoolean());

            // Normal non-sensitive context refresh on the same visit keeps availability live.
            assertTrue(registry.publishForegroundContext(calToken1, t1, "calendar", "alpha://calendar/day", "{\"dayEventCount\":\"2\"}", false, 30_000L));
            assertTrue(signed.availability().getAsBoolean());

            // Becoming sensitive immediately retires the visit permanently, even if later non-sensitive on same token.
            assertTrue(registry.publishForegroundContext(calToken1, t1, "calendar", "alpha://calendar", "{}", true, 30_000L));
            assertFalse(signed.availability().getAsBoolean());
            assertTrue(registry.publishForegroundContext(calToken1, t1, "calendar", "alpha://calendar/day", "{}", false, 30_000L));
            assertFalse(signed.availability().getAsBoolean());

            // Fresh capture works again, then leaving Calendar retires it even after returning on a new visit.
            var refreshed = overlay.captureCalendarRead();
            assertTrue(refreshed.availability().getAsBoolean());
            assertTrue(registry.clearForegroundContext(calToken1, t1, true));
            assertFalse(refreshed.availability().getAsBoolean());
            var calToken2 = new android.os.Binder() {
                boolean alive = true;
                @Override public boolean isBinderAlive() { return alive; }
            };
            assertTrue(registry.publishForegroundContext(calToken2, t2, "calendar", "alpha://calendar/day", "{}", false, 30_000L));
            assertFalse(refreshed.availability().getAsBoolean());

            // Binder death retires the active Calendar visit immediately.
            var secondVisit = overlay.captureCalendarRead();
            assertTrue(secondVisit.availability().getAsBoolean());
            calToken2.alive = false;
            assertFalse(secondVisit.availability().getAsBoolean());
        } finally {
            ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService.clearResident();
            registryHost.destroy();
            overlay.chatClientForTest().close();
        }
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    @Test public void brokerOverlayAvailabilityWorksOverSignedCalendarWithoutAccessibility() throws Exception {
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        var users = shadowOf(app.getSystemService(android.os.UserManager.class));
        users.setUserForeground(true);
        users.setUserUnlocked(true);
        users.setIsSystemUser(true);
        shadowOf(app.getSystemService(android.os.PowerManager.class)).setIsInteractive(true);
        var lock = shadowOf(app.getSystemService(android.app.KeyguardManager.class));
        lock.setKeyguardLocked(false);
        lock.setIsDeviceLocked(false);

        var packages = shadowOf(app.getPackageManager());
        var coreSig = new android.content.pm.Signature("30820122300d06092a864886f70d01010105000382010f00");
        var coreInfo = packages.getInternalMutablePackageInfo(app.getPackageName());
        coreInfo.signatures = new android.content.pm.Signature[] {coreSig};
        coreInfo.signingInfo = new android.content.pm.SigningInfo();
        shadowOf(coreInfo.signingInfo).setSignatures(coreInfo.signatures);
        packages.setPackagesForUid(android.os.Process.myUid(), app.getPackageName());

        String calendarPkg = "ai.alphacompute.native.calendar";
        int calendarUid = 20411;
        var calInfo = new android.content.pm.PackageInfo();
        calInfo.packageName = calendarPkg;
        calInfo.applicationInfo = new android.content.pm.ApplicationInfo();
        calInfo.applicationInfo.packageName = calendarPkg;
        calInfo.applicationInfo.uid = calendarUid;
        calInfo.signatures = new android.content.pm.Signature[] {coreSig};
        calInfo.signingInfo = new android.content.pm.SigningInfo();
        shadowOf(calInfo.signingInfo).setSignatures(calInfo.signatures);
        packages.installPackage(calInfo);
        packages.setPackagesForUid(calendarUid, calendarPkg);

        var registryHost = Robolectric.buildService(ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService.class).create();
        var serviceBinder = registryHost.get().onBind(new Intent(AlphaIpcContract.ACTION_CONTEXT_REGISTRY));
        var registry = ai.alphacompute.ipc.IAlphaContextRegistry.Stub.asInterface(new android.os.Binder() {
            @Override protected boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags)
                throws android.os.RemoteException {
                return serviceBinder.transact(code, data, reply, flags);
            }
        });
        var overlay = new AlphaFloatingOverlayController(app, () -> null);
        try {
            ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService.clearResident();
            assertNull(AlphaAccessibilityService.live());
            setField(overlay, "mode", AlphaFloatingOverlayController.Mode.PILL);
            var token = new android.os.Binder();
            org.robolectric.shadows.ShadowBinder.setCallingUid(calendarUid);
            long t1 = Math.max(1L, SystemClock.elapsedRealtimeNanos() - 10L);
            assertTrue(registry.publishForegroundContext(token, t1, "calendar", "alpha://calendar/day", "{}", false, 30_000L));

            var brokerSheet = overlay.captureBrokerCalendarRead(AlphaFloatingOverlayController.NATIVE_OVERLAY_PACKAGE);
            assertNotNull(brokerSheet);
            assertTrue(brokerSheet.current().getAsBoolean());
            assertTrue(brokerSheet.availability().getAsBoolean());

            assertTrue(registry.clearForegroundContext(token, t1, true));
            assertFalse(brokerSheet.availability().getAsBoolean());
        } finally {
            ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService.clearResident();
            registryHost.destroy();
            overlay.chatClientForTest().close();
        }
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    @Test public void availabilityWorksOverAssistVerifiedHomeWithoutAccessibilityAndRetiresOnLeaveOrSecondActivity() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        var users = shadowOf(app.getSystemService(android.os.UserManager.class));
        users.setUserForeground(true);
        users.setUserUnlocked(true);
        users.setIsSystemUser(true);
        shadowOf(app.getSystemService(android.os.PowerManager.class)).setIsInteractive(true);
        var lock = shadowOf(app.getSystemService(android.app.KeyguardManager.class));
        lock.setKeyguardLocked(false);
        lock.setIsDeviceLocked(false);
        Settings.Secure.putInt(app.getContentResolver(), "assist_structure_enabled", 1);

        String homePkg = "com.android.launcher3";
        String homeAct = "com.android.launcher3.uioverrides.QuickstepLauncher";
        var homeIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        var resolved = new android.content.pm.ResolveInfo();
        resolved.isDefault = true;
        resolved.activityInfo = new android.content.pm.ActivityInfo();
        resolved.activityInfo.packageName = homePkg;
        resolved.activityInfo.name = homeAct;
        shadowOf(app.getPackageManager()).setResolveInfosForIntent(homeIntent, List.of(resolved));

        AlphaFloatingOverlayController previousShared = getStaticField(AlphaFloatingOverlayController.class, "instance");
        var overlay = new AlphaFloatingOverlayController(app, () -> null);
        setStaticField(AlphaFloatingOverlayController.class, "instance", overlay);
        var role = new VoiceInteractionSession(app) {
            @Override public int getUserDisabledShowContext() { return 0; }
        };
        var session = new AlphaVoiceInteractionSession(app, new AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool(app));
        var screen = new AlphaNativeScreen(role, app, new android.os.Handler(Looper.getMainLooper()), unused -> {});
        setField(session, "nativeScreen", screen);
        VoiceInteractionSession.VisibleActivityCallback visibility = callConstructor(
            Class.forName(AlphaNativeScreen.class.getName() + "$Visibility")
                .asSubclass(VoiceInteractionSession.VisibleActivityCallback.class),
            from(AlphaNativeScreen.class, screen)
        );
        setField(screen, "visibility", visibility);
        var homeVisible = visibleActivity();
        var otherVisible = visibleActivity();
        var homeComponent = new ComponentName(homePkg, homeAct);
        var visit = session.new CoreAssistVisit();
        setField(session, "coreAssistVisit", visit);
        setField(overlay, "coreAssistVisit", visit);
        setField(overlay, "mode", AlphaFloatingOverlayController.Mode.SHEET);
        setField(overlay, "sheetPresentation", new Object());
        setField(overlay, "rootView", new View(app));
        overlay.setSeeScreenEnabledForTest(true);
        try {
            ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService.clearResident();
            assertNull(AlphaAccessibilityService.live());
            long now = SystemClock.uptimeMillis();
            session.onHandleAssist(fakeAssistState(homeVisible.getActivityId(), homeComponent, now, now, 1, false));
            // Not confirmed visible yet until VisibleActivityCallback reports homeVisible.
            assertFalse(overlay.captureCalendarRead().availability().getAsBoolean());

            visibility.onVisible(homeVisible);
            var captured = overlay.captureCalendarRead();
            assertNotNull(captured);
            assertTrue(captured.current().getAsBoolean());
            assertTrue(captured.availability().getAsBoolean());

            // Appearing second activity (split-screen / overlay activity) retires availability permanently.
            visibility.onVisible(otherVisible);
            assertFalse(captured.availability().getAsBoolean());
            visibility.onInvisible(otherVisible.getActivityId());
            assertFalse(captured.availability().getAsBoolean());

            // A blocked (FLAG_SECURE / assistBlocked) AssistStructure on Home must fail closed.
            var blockedVisit = session.new CoreAssistVisit();
            setField(session, "coreAssistVisit", blockedVisit);
            setField(overlay, "coreAssistVisit", blockedVisit);
            var blockedHome = visibleActivity();
            session.onHandleAssist(fakeAssistState(blockedHome.getActivityId(), homeComponent, now, now, 1, true));
            visibility.onVisible(blockedHome);
            assertFalse(overlay.captureCalendarRead().availability().getAsBoolean());
        } finally {
            setField(overlay, "coreAssistVisit", null);
            setField(session, "coreAssistVisit", null);
            setField(screen, "visibility", null);
            setStaticField(AlphaFloatingOverlayController.class, "instance", previousShared);
            ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService.clearResident();
            overlay.chatClientForTest().close();
        }
    }

    @Test public void collapseToPillForViewOpenForceCollapsesHalfHeightSheetOnlyWhenForced() {
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        var overlay = new AlphaFloatingOverlayController(app, () -> null);
        try {
            setField(overlay, "mode", AlphaFloatingOverlayController.Mode.SHEET);
            setField(overlay, "sheetDetent", AlphaOverlaySheetPhysics.SheetDetent.HALF);
            overlay.collapseToPillForViewOpen(false);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, getField(overlay, "mode"));

            overlay.collapseToPillForViewOpen(true);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, getField(overlay, "mode"));
        } finally {
            overlay.chatClientForTest().close();
        }
    }

    @Test public void liveChatHeightFollowsTheVisibleDetentAndIsWithdrawnOnLockOrPrivateForeground() throws Exception {
        var overlay = new AlphaFloatingOverlayController(org.robolectric.RuntimeEnvironment.getApplication(), () -> null);
        var metadata = new JSONObject();
        var observation = new JSONObject().put("sensitive", false).put("view", "home").put("revision", 1);
        metadata.put("observation", observation);
        try {
            setField(overlay, "keyguardHidden", false);
            assertNull(overlay.chatHeight());
            setField(overlay, "mode", AlphaFloatingOverlayController.Mode.PILL);
            assertEquals(AlphaOverlayChatClient.ChatHeight.HIDDEN, overlay.chatHeight());
            setField(overlay, "mode", AlphaFloatingOverlayController.Mode.VOICE_ACTIVE);
            assertEquals(AlphaOverlayChatClient.ChatHeight.BAR, overlay.chatHeight());
            setField(overlay, "mode", AlphaFloatingOverlayController.Mode.SHEET);
            AlphaOverlayChatClient.attachChatHeight(metadata, overlay.chatHeight(), true, false);
            assertEquals("sheet", observation.getString("chatHeight"));
            setField(overlay, "sheetDetent", AlphaOverlaySheetPhysics.SheetDetent.FULL);
            AlphaOverlayChatClient.attachChatHeight(metadata, overlay.chatHeight(), true, false);
            assertEquals("full", observation.getString("chatHeight"));
            AlphaOverlayChatClient.attachChatHeight(metadata, overlay.chatHeight(), false, false);
            assertFalse(observation.has("chatHeight"));
            AlphaOverlayChatClient.attachChatHeight(metadata, overlay.chatHeight(), true, true);
            assertFalse(observation.has("chatHeight"));
            observation.put("sensitive", true).put("chatHeight", "bar");
            AlphaOverlayChatClient.attachChatHeight(metadata, overlay.chatHeight(), true, false);
            assertFalse(observation.has("chatHeight"));
            setField(overlay, "protectedForeground", true);
            assertNull(overlay.chatHeight());
            setField(overlay, "protectedForeground", false);
            setField(overlay, "keyguardHidden", true);
            assertNull(overlay.chatHeight());
        } finally {
            overlay.chatClientForTest().close();
        }
    }

    // spec/app/shell/index.md, "Story: Move between Home and the apps"
    @Test public void lateAttachmentAndWakeRecheckAccessibilityWithoutTrustingAnOldForeground() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        var users = shadowOf(app.getSystemService(android.os.UserManager.class));
        users.setUserForeground(true);
        users.setUserUnlocked(true);
        var handler = shadowOf(Looper.getMainLooper());
        var retired = Robolectric.buildService(AlphaAccessibilityService.class).create();
        var current = Robolectric.buildService(AlphaAccessibilityService.class).create();
        AlphaAccessibilityService.setOverlayLifecycleListener(null);
        callInstanceMethod(retired.get(), "onServiceConnected");
        setField(retired.get(), "activePackage", "example.app");
        var overlay = new AlphaFloatingOverlayController(app, () -> null);
        try {
            ExecutorService first = getField(retired.get(), "overlayEnvExecutor");
            first.submit(() -> {}).get(2, TimeUnit.SECONDS);
            handler.idle();
            AtomicReference<?> initial = getField(retired.get(), "latestForegroundCheck");
            assertNotNull(initial.get());
            assertSame(retired.get(), getField(overlay, "accessibilityHost"));
            assertFalse((boolean) getField(overlay, "foregroundConfirmed"));
            overlay.onForegroundWindowChanged("example.app", "Main", true, false);
            handler.idle();
            assertTrue((boolean) getField(overlay, "foregroundConfirmed"));
            assertTrue(overlay.isSensitiveHidden());

            setField(current.get(), "activePackage", "example.app");
            callInstanceMethod(current.get(), "onServiceConnected");
            ExecutorService worker = getField(current.get(), "overlayEnvExecutor");
            worker.submit(() -> {}).get(2, TimeUnit.SECONDS);
            handler.idle();
            retired.destroy();
            handler.idle();
            assertSame(current.get(), getField(overlay, "accessibilityHost"));
            assertFalse((boolean) getField(overlay, "foregroundConfirmed"));
            assertTrue(overlay.isSensitiveHidden());
            AtomicReference<?> requests = getField(current.get(), "latestForegroundCheck");
            Object registration = requests.get();
            assertNotNull(registration);

            android.content.BroadcastReceiver receiver = getField(overlay, "screenReceiver");
            users.setUserUnlocked(false);
            receiver.onReceive(app, new Intent(Intent.ACTION_USER_PRESENT));
            handler.idle();
            assertSame(registration, requests.get());
            users.setUserUnlocked(true);
            handler.idleFor(java.time.Duration.ofMillis(1040));
            worker.submit(() -> {}).get(2, TimeUnit.SECONDS);
            handler.idle();
            assertNotNull(requests.get());
            org.junit.Assert.assertNotSame(registration, requests.get());
            assertTrue(overlay.isSensitiveHidden());
            assertNull(getField(overlay, "rootView"));
            overlay.onForegroundWindowChanged("example.app", "Main", false, false);
            handler.idle();
            assertFalse(overlay.isSensitiveHidden());
        } finally {
            users.setUserUnlocked(true);
            current.destroy();
            handler.idle();
            AlphaAccessibilityService.setOverlayLifecycleListener(null);
            overlay.chatClientForTest().close();
            ShadowChoreographer.reset();
        }
    }

    // spec/app/shell/index.md, "Story: Move between Home and the apps"
    @Test public void fallbackRechecksDeviceStateWhenTheOwnerUnlocksDuringServiceStartup() {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        var users = shadowOf(app.getSystemService(android.os.UserManager.class));
        users.setUserForeground(true);
        users.setUserUnlocked(false);
        var overlay = new AlphaFloatingOverlayController(app, () -> null);
        var handler = shadowOf(Looper.getMainLooper());
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);
        try {
            overlay.attachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertNull(getField(overlay, "rootView"));
            android.content.BroadcastReceiver receiver = getField(overlay, "screenReceiver");
            receiver.onReceive(app, new Intent(Intent.ACTION_USER_UNLOCKED));
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertNull(getField(overlay, "rootView"));
            assertNotNull(getField(overlay, "keyguardPollTask"));
            handler.idleFor(java.time.Duration.ofMillis(1040));
            assertNull(getField(overlay, "rootView"));
            assertNull(getField(overlay, "keyguardPollTask"));
            receiver.onReceive(app, new Intent(Intent.ACTION_USER_PRESENT));
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertNull(getField(overlay, "rootView"));
            users.setUserUnlocked(true);
            assertTrue(AlphaIpcContract.isInteractiveAndUnlocked(app));
            handler.idleFor(java.time.Duration.ofMillis(1040));
            assertEquals(BuildConfig.ALPHA_CORE_HEADLESS, getField(overlay, "rootView") != null);
            assertFalse(overlay.isSheetExpanded());
            overlay.detachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertNull(getField(overlay, "rootView"));
            setField(overlay, "keyguardHidden", true);
            overlay.attachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertEquals(BuildConfig.ALPHA_CORE_HEADLESS, getField(overlay, "rootView") != null);
            assertFalse(overlay.isSheetExpanded());
        } finally {
            users.setUserUnlocked(true);
            overlay.detachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);
            AlphaOverlayChatClient client = getField(overlay, "chatClient");
            client.close();
            ShadowChoreographer.reset();
        }
    }

    // spec/app/shell/index.md, "Story: Move between Home and the apps"
    @Test public void onlyTheProtectedOwnerPresentBroadcastAcceptsSystemUiFromAnotherUid() {
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        var context = new android.content.ContextWrapper(app) {
            final Map<String, Integer> flagsByAction = new java.util.HashMap<>();
            @Override public Context getApplicationContext() { return this; }
            @Override public Intent registerReceiver(android.content.BroadcastReceiver receiver,
                    android.content.IntentFilter filter, int flags) {
                if (filter.hasAction(Intent.ACTION_USER_PRESENT) || filter.hasAction(Intent.ACTION_SCREEN_ON)) {
                    for (int i = 0; i < filter.countActions(); i++) flagsByAction.put(filter.getAction(i), flags);
                }
                return super.registerReceiver(receiver, filter, flags);
            }
        };
        var overlay = new AlphaFloatingOverlayController(context, () -> null);
        try {
            assertEquals(Map.of(
                Intent.ACTION_SCREEN_ON, Context.RECEIVER_NOT_EXPORTED,
                Intent.ACTION_SCREEN_OFF, Context.RECEIVER_NOT_EXPORTED,
                Intent.ACTION_USER_UNLOCKED, Context.RECEIVER_NOT_EXPORTED,
                Intent.ACTION_USER_PRESENT, Context.RECEIVER_EXPORTED
            ), context.flagsByAction);
        } finally {
            overlay.chatClientForTest().close();
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test public void onlyTheSliderRectangleYieldsTouchesOnEitherEdge() {
        for (int x : List.of(21, 901)) {
            var slider = new android.graphics.Region(x, 802, x + 158, 1759);
            var region = AlphaFloatingOverlayController.sheetTouches(1080, 2424, slider);
            assertTrue(region.contains(x, 801));
            assertTrue(region.contains(x, 1759));
            assertTrue(region.contains(x - 1, 900));
            assertTrue(region.contains(x + 158, 900));
            assertFalse(region.contains(x, 802));
            assertFalse(region.contains(x + 157, 1758));
        }
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test public void volumeWindowGapsStayWithTheSheetAndSnapshotSurvivesWindowReuse() {
        for (int x : List.of(21, 901)) {
            var shape = new android.graphics.Region(x, 802, x + 158, 1100);
            shape.op(x + 40, 1200, x + 118, 1759, android.graphics.Region.Op.UNION);
            var bounds = new AlphaAccessibilityService.VolumeRail(x == 21, 901, x, 802, x + 158, 1759);
            var rail = bounds.withShape(shape);
            assertEquals(rail, bounds.withShape(new android.graphics.Region(shape)));
            assertNotEquals(bounds, rail);
            shape.setEmpty();
            var local = rail.localRegion(10, 100, 1060, 1550);
            var touches = AlphaFloatingOverlayController.sheetTouches(1060, 1550, local);
            assertFalse(touches.contains(x, 702));
            assertTrue(touches.contains(x + 50, 1050));
            assertTrue(touches.contains(x, 1150));
            assertFalse(touches.contains(x + 50, 1150));
            assertFalse(local.contains(x + 50, 1550));
            local.setEmpty();
            assertFalse(rail.localRegion(10, 100, 1060, 1550).isEmpty());
        }
    }

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    @Test public void openingAssistantHidesTheDockWithoutLosingAFirstUnsentVoiceDraft() {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
        var owner = new ai.alphacompute.alphaphone.AlphaAgentService.Session(5, "owner");
        var overlay = new AlphaFloatingOverlayController(app, () -> owner);
        var handler = shadowOf(Looper.getMainLooper());
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);
        try {
            overlay.onForegroundWindowChanged("ai.alphacompute.native.notes", "Notes", false, false);
            overlay.attachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            overlay.onVoiceDraft("check my calendar");
            handler.idleFor(java.time.Duration.ofMillis(400));
            assertTrue(overlay.isSheetExpanded());
            EditText field = getField(overlay, "inputField");
            assertEquals("check my calendar", field.getText().toString());
            var route = overlay.chatClientForTest().draftRoute();
            overlay.onForegroundWindowChanged(AlphaFloatingOverlayController.NATIVE_ASSISTANT_PACKAGE, "AssistantActivity", false, false);
            handler.idleFor(java.time.Duration.ofMillis(400));
            assertFalse(overlay.isSheetExpanded());
            assertFalse(overlay.isRootVisible());
            assertTrue((overlay.currentWindowFlags() & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0);
            overlay.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, null);
            handler.idleFor(java.time.Duration.ofMillis(400));
            assertTrue(overlay.isSheetExpanded());
            assertSame(field, getField(overlay, "inputField"));
            assertEquals("check my calendar", field.getText().toString());
            assertEquals(route, overlay.chatClientForTest().draftRoute());
            assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
            field.setText("");
            overlay.collapseSheet();
            handler.idleFor(java.time.Duration.ofMillis(400));
            assertNull(getField(overlay, "rootView"));
        } finally {
            overlay.detachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);
            overlay.chatClientForTest().close();
            ShadowChoreographer.reset();
        }
    }

    @Test public void volumePanelYieldsTouchesAndReturnsTheSameListeningSheetAndDraft() {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
        var owner = new ai.alphacompute.alphaphone.AlphaAgentService.Session(5, "owner");
        var overlay = new AlphaFloatingOverlayController(app, () -> owner);
        var handler = shadowOf(Looper.getMainLooper());
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);
        try {
            overlay.onForegroundWindowChanged("ai.alphacompute.native.notes", "Notes", false, false);
            overlay.attachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            overlay.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, null);
            handler.idleFor(java.time.Duration.ofMillis(400));
            EditText field = getField(overlay, "inputField");
            field.setText("keep this draft");
            field.setSelection(2, 8);
            Object visit = getField(overlay, "sheetPresentation");
            var route = overlay.chatClientForTest().draftRoute();
            setField(overlay, "voiceListening", true);
            setField(overlay, "activeWindowType", android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);
            int flags = overlay.currentWindowFlags();
            android.view.WindowManager.LayoutParams layout = getField(overlay, "sheetLayoutParams");
            int ime = layout.softInputMode;
            overlay.onOverlayEnvironmentChanged(false, true, false, new AlphaAccessibilityService.VolumeRail(false, 901, 901, 802, 1059, 1759));
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertTrue(overlay.isSheetExpanded());
            assertTrue(overlay.isRootVisible());
            assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT, layout.width);
            assertEquals(android.view.Gravity.FILL, layout.gravity);
            assertTrue((layout.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) != 0);
            assertEquals(0, layout.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            assertEquals(ime, layout.softInputMode);
            overlay.onOverlayEnvironmentChanged(false, true, false, null);
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT, layout.width);
            assertEquals(android.view.Gravity.FILL, layout.gravity);
            assertEquals(flags, overlay.currentWindowFlags());
            assertSame(visit, getField(overlay, "sheetPresentation"));
            assertSame(field, getField(overlay, "inputField"));
            assertEquals("keep this draft", field.getText().toString());
            assertEquals(2, field.getSelectionStart());
            assertEquals(8, field.getSelectionEnd());
            assertEquals(route, overlay.chatClientForTest().draftRoute());
            assertTrue(Boolean.TRUE.equals(getField(overlay, "voiceListening")));
            overlay.onOverlayEnvironmentChanged(true, false, false, null);
            handler.idleFor(java.time.Duration.ofMillis(500));
            assertFalse(overlay.isSheetExpanded());
        } finally {
            overlay.detachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);
            overlay.chatClientForTest().close();
            ShadowChoreographer.reset();
        }
    }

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

    // spec/app/assistant/composer.md, "Story: Write in the conversation showing"
    @Test public void accessibilityDisconnectRehostsPlainDraftWithoutOldScreenOrAutoSend() throws Exception {
        assertDraftRehost(false);
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Config(sdk = {34, 35})
    @Test public void accessibilityDisconnectDropsLateScreenshotButRehostsTextAndSelection() throws Exception {
        assertDraftRehost(true);
    }

    private void assertDraftRehost(boolean capturing) throws Exception {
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
            View previousSend = getField(overlay, "sendButton");
            View previousScreen = getField(overlay, "attachScreenshotTile");
            View attach = getField(overlay, "attachButton");
            String text = "  review this exact draft  ";
            original.setText(text);
            original.setSelection(2, 8);
            setField(overlay, "activeWindowType", android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);
            overlay.setSeeScreenEnabledForTest(true);
            if (capturing) {
                var source = new AlphaAccessibilityService.CapturedObservation(1, "ai.alphacompute.native.notes", "", null,
                    ai.alphacompute.control.AlphaControlPolicy.ScreenProtection.ScreenClear, 1, 31, List.of());
                var client = overlay.chatClientForTest();
                setField(client, "screenObservation", (java.util.function.Supplier<AlphaAccessibilityService.CapturedObservation>) () -> source);
                setField(client, "screenJpeg", (AlphaOverlayChatClient.ScreenJpeg) (pkg, id) -> {
                    overlay.onAccessibilityDisconnected();
                    return new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2, (byte) 0xFF, (byte) 0xD9};
                });
                overlay.setCapturedScreenForTest(AlphaOverlayChatClient.snapshotFromUnpreparedObservation(source, "Notes", true, ""));
                assertTrue(attach.performClick());
                handler.idleFor(java.time.Duration.ofMillis(300));
                assertTrue("Screenshot tile hidden", previousScreen.isShown());
                assertTrue("Screenshot tile disabled", previousScreen.isEnabled());
                assertNotNull("Editor window token", original.getWindowToken());
                org.junit.Assert.assertSame("Screen and editor window", original.getWindowToken(), previousScreen.getWindowToken());
                assertTrue(previousScreen.performClick());
                ExecutorService worker = getField(client, "worker");
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                assertNotNull(getField(overlay, "screenshotRequest"));
                assertFalse(previousSend.isEnabled());
            } else {
                overlay.setCapturedScreenForTest(new AlphaOverlayChatClient.ScreenSnapshot(
                    "private.app", "private label", "https://private.example", false, false, "private summary", 1, 42));
                assertTrue(attach.performClick());
                assertTrue(previousScreen.isEnabled());
                assertTrue(previousScreen.hasOnClickListeners());
                overlay.onAccessibilityDisconnected();
            }
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertNull(getField(overlay, "screenshotRequest"));
            assertEquals(0, overlay.pendingAttachmentCount());
            assertTrue(overlay.isSheetExpanded());
            EditText replacement = getField(overlay, "inputField");
            assertTrue(replacement != original);
            assertEquals(text, replacement.getText().toString());
            assertEquals(2, replacement.getSelectionStart());
            assertEquals(8, replacement.getSelectionEnd());
            original.onEditorAction(EditorInfo.IME_ACTION_SEND);
            previousSend.performClick();
            assertEquals(text, replacement.getText().toString());
            assertFalse(overlay.hasPendingExpand());
            assertNull(getField(overlay, "capturedScreen"));
            if (!capturing) {
                overlay.setSeeScreenEnabledForTest(true);
                overlay.setCapturedScreenForTest(new AlphaOverlayChatClient.ScreenSnapshot(
                    "ai.alphacompute.native.notes", "Notes", null, false, false, "New note", 1, 43));
                View currentAttach = getField(overlay, "attachButton");
                View currentTray = getField(overlay, "attachMediaSheet");
                View currentScreen = getField(overlay, "attachScreenshotTile");
                assertTrue(currentAttach.performClick());
                assertTrue(currentScreen.isShown());
                assertTrue(currentScreen.isEnabled());
                previousScreen.performClick();
                assertTrue(currentTray.isShown());
                assertNull(getField(overlay, "screenshotRequest"));
                assertEquals(0, overlay.pendingAttachmentCount());
                assertEquals(text, replacement.getText().toString());
            }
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

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Config(sdk = {33, 35})
    @Test public void screenshotRequiresTheSameServingOwnerAndWindowUntilItReachesTheDraft() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
        var owner = new ai.alphacompute.alphaphone.AlphaAgentService.Session(5, "owner");
        var serving = new AtomicReference<>(owner);
        var overlay = new AlphaFloatingOverlayController(app, serving::get);
        var handler = shadowOf(Looper.getMainLooper());
        var client = overlay.chatClientForTest();
        ExecutorService worker = getField(client, "worker");
        var source = new AlphaAccessibilityService.CapturedObservation(1, "ai.alphacompute.native.notes", "", null,
            ai.alphacompute.control.AlphaControlPolicy.ScreenProtection.ScreenClear, 1, 31, List.of());
        setField(client, "screenObservation", (java.util.function.Supplier<AlphaAccessibilityService.CapturedObservation>) () -> source);
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);
        try {
            overlay.onForegroundWindowChanged(source.packageName, "Notes", false, false);
            overlay.attachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            overlay.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, null);
            handler.idleFor(java.time.Duration.ofMillis(32));
            overlay.setSeeScreenEnabledForTest(true);
            EditText field = getField(overlay, "inputField");
            field.setText("keep this");
            View attach = getField(overlay, "attachButton");
            View screen = getField(overlay, "attachScreenshotTile");
            for (String change : List.of("offline", "stopped", "owner", "restarted", "window", "unchanged")) {
                serving.set(change.equals("offline") ? null : owner);
                var captured = new AtomicBoolean();
                setField(client, "screenJpeg", (AlphaOverlayChatClient.ScreenJpeg) (pkg, id) -> {
                    captured.set(true);
                    switch (change) {
                        case "stopped" -> serving.set(null);
                        case "owner" -> serving.set(new ai.alphacompute.alphaphone.AlphaAgentService.Session(5, "other"));
                        case "restarted" -> serving.set(new ai.alphacompute.alphaphone.AlphaAgentService.Session(6, "owner"));
                        case "window" -> AlphaAccessibilityService.finishScreenshotWindow(getField(overlay, "screenshotRequest"));
                    }
                    return new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2, (byte) 0xFF, (byte) 0xD9};
                });
                overlay.setCapturedScreenForTest(AlphaOverlayChatClient.snapshotFromUnpreparedObservation(source, "Notes", true, ""));
                assertTrue(attach.performClick());
                handler.idleFor(java.time.Duration.ofMillis(300));
                assertTrue(screen.performClick());
                handler.idleFor(java.time.Duration.ofMillis(300));
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                handler.idleFor(java.time.Duration.ofMillis(32));
                assertEquals(change, !change.equals("offline"), captured.get());
                assertNull(getField(overlay, "screenshotRequest"));
                assertEquals(change, change.equals("unchanged") ? 1 : 0, overlay.pendingAttachmentCount());
                assertEquals(change, "keep this", field.getText().toString());
                assertTrue(change, overlay.isRootVisible());
            }
            var pixels = Bitmap.createBitmap(540, 960, Bitmap.Config.ARGB_8888);
            var bytes = new java.io.ByteArrayOutputStream();
            try {
                assertTrue(pixels.compress(Bitmap.CompressFormat.JPEG, 85, bytes));
            } finally {
                pixels.recycle();
            }
            var image = AlphaOverlayAttachments.fromJpegBytes(bytes.toByteArray(), "First.jpg");
            assertNotNull(image);
            var other = new AlphaOverlayAttachments.AttachmentItem("saved-2", "Second.png", "image/png", "Ag==", true);
            var receipts = new ArrayList<Integer>();
            Runnable attached = () -> receipts.add(overlay.pendingAttachmentCount());
            var stale = overlay.reserveSavedScreenshot(SystemClock.elapsedRealtime(), source.packageName, attached);
            assertNotNull(stale);
            serving.set(new ai.alphacompute.alphaphone.AlphaAgentService.Session(6, "other"));
            stale.accept(image);
            assertEquals(1, overlay.pendingAttachmentCount());
            serving.set(owner);
            handler.idleFor(java.time.Duration.ofMillis(32));
            long taken = SystemClock.elapsedRealtime();
            assertNull(overlay.reserveSavedScreenshot(taken, "another.app", attached));
            var first = overlay.reserveSavedScreenshot(taken, source.packageName, attached);
            assertNotNull(first);
            assertNull(overlay.reserveSavedScreenshot(taken, source.packageName, attached));
            handler.idleFor(java.time.Duration.ofMillis(32));
            var next = overlay.reserveSavedScreenshot(SystemClock.elapsedRealtime(), source.packageName, attached);
            assertNotNull(next);
            View send = getField(overlay, "sendButton");
            assertFalse(send.isEnabled());
            assertTrue(receipts.isEmpty());
            field.append(" and this");
            field.setSelection(5, 9);
            boolean focused = field.hasFocus();
            first.accept(image);
            assertEquals(List.of(2), receipts);
            assertFalse(send.isEnabled());
            LinearLayout row = getField(overlay, "pendingAttachmentsRow");
            var buttons = new ArrayList<View>();
            row.findViewsWithText(buttons, "Remove " + image.name(), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            assertEquals(1, buttons.size());
            View remove = buttons.get(0);
            next.accept(other);
            assertEquals(List.of(2, 3), receipts);
            assertTrue(send.isEnabled());
            for (var rejected : java.util.Arrays.asList(image, null)) {
                handler.idleFor(java.time.Duration.ofMillis(32));
                var read = overlay.reserveSavedScreenshot(SystemClock.elapsedRealtime(), source.packageName, attached);
                assertNotNull(read);
                read.accept(rejected);
                assertEquals(List.of(2, 3), receipts);
                assertTrue(send.isEnabled());
            }
            assertEquals("keep this and this", field.getText().toString());
            List<AlphaOverlayAttachments.AttachmentItem> files = getField(overlay, "pendingAttachments");
            assertEquals(List.of(image, other), files.subList(1, files.size()));
            assertEquals(3, overlay.pendingAttachmentCount());
            var original = files.get(0);
            assertTrue(remove.performClick());
            assertEquals(List.of(original, other), files);
            handler.idleFor(java.time.Duration.ofMillis(32));
            var again = overlay.reserveSavedScreenshot(SystemClock.elapsedRealtime(), source.packageName, attached);
            assertNotNull(again);
            again.accept(image);
            remove.performClick();
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertEquals(List.of(original, other, image), files);
            assertEquals("keep this and this", field.getText().toString());
            assertEquals(5, field.getSelectionStart());
            assertEquals(9, field.getSelectionEnd());
            assertEquals(focused, field.hasFocus());
            assertTrue(send.isEnabled());
        } finally {
            overlay.detachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);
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
                if (change.equals("owner") || change.equals("screen")) setField(overlay, "screenshotRequest", new Object());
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
                SystemClock.uptimeMillis() + 5_000, null, null, null));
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
        var ticket = new AlphaVoiceInteractionSession.ScreenRefresh("nonce", target.getPackageName(), 500, current::get, true, null);
        assertTrue(ticket.accepts(510, 550, 600, target));
        assertFalse(ticket.accepts(499, 550, 600, target));
        assertFalse(ticket.accepts(510, 509, 600, target));
        assertFalse(ticket.accepts(510, 601, 600, target));
        assertFalse(ticket.accepts(510, 550, 2500, target));
        assertFalse(ticket.accepts(510, 550, 600, null));
        assertFalse(ticket.accepts(510, 550, 600, new android.content.ComponentName("other.app", "Other")));
        assertFalse(new AlphaVoiceInteractionSession.ScreenRefresh("nonce", target.getPackageName(), 500, current::get, false, null)
            .accepts(510, 550, 600, target));
        var settings = new android.content.ComponentName("ai.alphacompute.os.settings", "ai.alphacompute.os.settings.AlphaSettingsHubActivity");
        var approval = new android.content.ComponentName(settings.getPackageName(), "other.Approval");
        var blocked = new AlphaVoiceInteractionSession.ScreenRefresh("nonce", settings.getPackageName(), 500, current::get, true, null);
        var controls = new AlphaVoiceInteractionSession.ScreenRefresh("nonce", settings.getPackageName(), 500, current::get, true, settings);
        assertFalse(blocked.accepts(510, 550, 600, settings));
        assertFalse(controls.accepts(510, 550, 600, approval));
        assertFalse(new AlphaVoiceInteractionSession.ScreenRefresh("nonce", approval.getPackageName(), 500, current::get, true, approval)
            .accepts(510, 550, 600, approval));
        assertTrue(controls.accepts(510, 550, 600, settings));
        current.set(false);
        assertFalse(controls.accepts(510, 550, 600, settings));
        assertFalse(ticket.accepts(510, 550, 600, target));
    }

    private static VoiceInteractionSession.ActivityId activityId() {
        return callConstructor(VoiceInteractionSession.ActivityId.class, from(int.class, 41),
            from(android.os.IBinder.class, new android.os.Binder()));
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    @Test public void calendarAvailabilityChecksTheInstalledCalendarSignature() {
        try (var controller = org.robolectric.Robolectric.buildActivity(Activity.class).setup()) {
            var host = controller.get();
            var pkg = "ai.alphacompute.native.calendar";
            signApp(host, host.getPackageName());
            if (!AlphaIpcContract.CORE_PACKAGE.equals(host.getPackageName())) signApp(host, AlphaIpcContract.CORE_PACKAGE);
            var selected = AlphaFloatingOverlayController.residentCalendarSurface(pkg, "");
            assertNotNull(selected);
            assertNull(AlphaFloatingOverlayController.residentCalendarSurface("com.android.inputmethod.latin", ""));
            assertNull(AlphaFloatingOverlayController.residentCalendarSurface("ai.alphacompute.calendar", "CalendarActivity"));
            assertFalse(selected.signedAndCurrent(host, pkg, ""));
            assertFalse(ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.isAvailabilitySurface(host, pkg, "CalendarActivity"));
            signApp(host, pkg);
            assertTrue(selected.signedAndCurrent(host, pkg, ""));
            assertFalse(selected.signedAndCurrent(host, pkg, "OtherActivity"));
            assertFalse(selected.signedAndCurrent(host, "other.app", ""));
            assertTrue(ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.isAvailabilitySurface(host, pkg, "CalendarActivity"));

            // Home launcher also qualifies for resident availability checks (including when the IME holds activePackage).
            String homePkg = "com.android.launcher3";
            String homeAct = "com.android.launcher3.uioverrides.QuickstepLauncher";
            var homeIntent = new android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_HOME);
            var resolved = new android.content.pm.ResolveInfo();
            resolved.isDefault = true;
            resolved.activityInfo = new android.content.pm.ActivityInfo();
            resolved.activityInfo.packageName = homePkg;
            resolved.activityInfo.name = homeAct;
            shadowOf(host.getPackageManager()).setResolveInfosForIntent(homeIntent, java.util.List.of(resolved));
            var homeSurface = AlphaFloatingOverlayController.residentAvailabilitySurface(host, homePkg, homeAct);
            assertNotNull(homeSurface);
            assertTrue(homeSurface.signedAndCurrent(host, homePkg, homeAct));
            assertFalse(homeSurface.signedAndCurrent(host, homePkg, "com.android.launcher3.QuickstepWidgetPickerActivity"));
            assertFalse(homeSurface.signedAndCurrent(host, "other.launcher", homeAct));
            assertNull(AlphaFloatingOverlayController.residentAvailabilitySurface(host, homePkg, ""));
            assertNull(AlphaFloatingOverlayController.residentAvailabilitySurface(host, homePkg, "com.android.launcher3.RecentsActivity"));
            assertNull(AlphaFloatingOverlayController.residentAvailabilitySurface(host, "com.android.inputmethod.latin", "SoftInputWindow"));
        }
    }

    private static void signApp(Activity host, String name) {
        var info = new android.content.pm.PackageInfo();
        info.packageName = name;
        info.applicationInfo = new android.content.pm.ApplicationInfo();
        info.applicationInfo.packageName = name;
        info.signatures = new android.content.pm.Signature[] {new android.content.pm.Signature(new byte[] {2, 4, 7})};
        info.signingInfo = new android.content.pm.SigningInfo();
        shadowOf(info.signingInfo).setSignatures(info.signatures);
        shadowOf(host.getPackageManager()).installPackage(info);
    }

    /** A real signed foreground target with a unique Android assist token and a controllable role grant. */
    private static final class ComposingControls {
        final ComponentName app;
        final VoiceInteractionSession.ActivityId id = activityId();
        final AtomicBoolean permitted = new AtomicBoolean(true);
        final AlphaFloatingOverlayController overlay;
        final AlphaVoiceInteractionSession session;
        final AlphaVoiceInteractionSession.CoreAssistVisit visit;
        final AlphaNativeScreen screen;
        final EditText field;
        final VoiceInteractionSession.VisibleActivityCallback visibility;
        final java.util.Set<VoiceInteractionSession.ActivityId> visible;

        ComposingControls(Activity host, boolean listening) throws Exception {
            this(host, listening, new ComponentName("ai.alphacompute.native.calendar",
                "ai.alphacompute.nativeapp.calendar.CalendarActivity"));
        }

        ComposingControls(Activity host, boolean listening, ComponentName app) throws Exception {
            this.app = app;
            shadowOf(host.getApplication().getSystemService(android.os.UserManager.class)).setUserForeground(true);
            signApp(host, host.getPackageName());
            if (!AlphaIpcContract.CORE_PACKAGE.equals(host.getPackageName())) signApp(host, AlphaIpcContract.CORE_PACKAGE);
            signApp(host, app.getPackageName());
            var role = new VoiceInteractionSession(host) {
                @Override public int getUserDisabledShowContext() { return permitted.get() ? 0 : SHOW_WITH_ASSIST; }
            };
            session = new AlphaVoiceInteractionSession(host, new AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool(host));
            screen = new AlphaNativeScreen(role, host, new android.os.Handler(Looper.getMainLooper()), unused -> {});
            setField(session, "nativeScreen", screen);
            visibility = callConstructor(Class.forName(AlphaNativeScreen.class.getName() + "$Visibility")
                .asSubclass(VoiceInteractionSession.VisibleActivityCallback.class), from(AlphaNativeScreen.class, screen));
            setField(screen, "visibility", visibility);
            visible = getField(screen, "visibleActivities");
            visible.add(id);
            assertNotNull(screen.seeForeground(id, app, 1));
            assertTrue(screen.foregroundAvailable());
            overlay = new AlphaFloatingOverlayController(host, () -> null);
            visit = session.new CoreAssistVisit();
            setField(session, "coreAssistVisit", visit);
            setField(overlay, "coreAssistVisit", visit);
            boolean localBrowser = AlphaNativeScreen.BROWSER_ACTIVITY.equals(app);
            setField(visit, "localBrowser", localBrowser);
            setField(visit, "admittedOwnedApp", !localBrowser);
            setField(visit, "localAssistant", screen.isSignedLocalAssistant(app));
            setField(overlay, "sheetOverAssistant", visit.localAssistant());
            setField(overlay, "mode", AlphaFloatingOverlayController.Mode.SHEET);
            setField(overlay, "sheetPresentation", new Object());
            setField(overlay, "rootView", new View(host));
            setField(overlay, "foregroundPackage", app.getPackageName());
            setField(overlay, "foregroundActivity", app.getClassName());
            overlay.setSeeScreenEnabledForTest(true);
            field = new EditText(host);
            if (!listening) field.setText("What controls are available?");
            setField(overlay, "inputField", field);
            setField(overlay, "voiceListening", listening);
        }

        void attachScreenshot() {
            var image = new AlphaOverlayAttachments.AttachmentItem("saved", "Screenshot.png", "image/png", "AQ==", true);
            boolean added = callInstanceMethod(overlay, "addPendingAttachment", from(AlphaOverlayAttachments.AttachmentItem.class, image));
            assertTrue(added);
        }

        AlphaNativeScreen.ControlInstance repeat() {
            return window(app.getClassName());
        }

        AlphaNativeScreen.ControlInstance window(String activity) {
            overlay.onForegroundWindowChanged(app.getPackageName(), activity, false, true);
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(getField(overlay, "capturedScreen"));
            assertNull(getField(overlay, "pendingScreenRefresh"));
            assertNull(getField(visit, "screenRefresh"));
            assertFalse(screen.foregroundAvailable());
            return getField(visit, "controlsToCheck");
        }
    }

    private static android.service.voice.VisibleActivityInfo visibleActivity() {
        return callConstructor(android.service.voice.VisibleActivityInfo.class, from(int.class, 41),
            from(android.os.IBinder.class, new android.os.Binder()));
    }

    @Test public void refreshedActivityWaitsForTheOutgoingWindowAndOnlyCompletesOnce() throws Exception {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var task = new ComposingControls(activity.get(), false);
            task.screen.forgetForeground();
            var next = visibleActivity();
            int[] calls = {0};
            task.screen.awaitRefreshVisibility(next.getActivityId(), SystemClock.uptimeMillis() + 2000, () -> calls[0]++);
            task.visibility.onVisible(next);
            assertEquals(0, calls[0]);
            assertFalse(task.screen.foregroundAvailable());
            task.visibility.onInvisible(task.id);
            assertTrue(task.screen.soleVisible(next.getActivityId()));
            assertEquals(1, calls[0]);
            task.visibility.onVisible(next);
            assertEquals(1, calls[0]);
        }
    }

    @Test public void lateVisibilityCannotReviveAnExpiredOrReplacedVisit() throws Exception {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            for (String event : java.util.List.of("expiry", "another", "lost", "retired")) {
                var task = new ComposingControls(activity.get(), false);
                task.screen.forgetForeground();
                var next = visibleActivity();
                var other = visibleActivity();
                var accepted = new AtomicBoolean();
                task.screen.awaitRefreshVisibility(next.getActivityId(), SystemClock.uptimeMillis() + 2000,
                    () -> accepted.set(true));
                task.visibility.onVisible(next);
                switch (event) {
                    case "expiry" -> shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(2000));
                    case "another" -> {
                        task.visibility.onVisible(other);
                        task.visibility.onInvisible(other.getActivityId());
                    }
                    case "lost" -> {
                        task.visibility.onInvisible(next.getActivityId());
                        task.visibility.onVisible(next);
                    }
                    case "retired" -> task.screen.forgetForeground();
                }
                task.visibility.onInvisible(task.id);
                assertFalse(event, accepted.get());
            }
        }
    }

    @Config(shadows = NativeActions.class)
    @Test public void repeatedKeyboardEventsKeepOnlyTheSignedInstanceAndNeverRetargetTheDraft() throws Exception {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            for (String app : List.of("calendar", "settings", "wallet", "workflows")) {
                var component = new ComponentName("ai.alphacompute." + app, AlphaSuitePolicy.SUITE_ACTIVITY);
                var standalone = new ComposingControls(activity.get(), false, component);
                standalone.field.setText("");
                assertTrue(standalone.field.requestFocus());
                var retained = standalone.repeat();
                assertNotNull(retained);
                standalone.field.setText("What controls are available?");
                assertSame(retained, standalone.repeat());
                standalone.attachScreenshot();
                assertSame(retained, standalone.repeat());
                assertTrue(retained.accepts(component, standalone.id));
                assertFalse(retained.accepts(component, activityId()));
                assertFalse(retained.accepts(new ComponentName(component.getPackageName(), "OtherActivity"), standalone.id));
                var refresh = new AlphaVoiceInteractionSession.ScreenRefresh("visit", component.getPackageName(), 500,
                    retained.current(), true, component);
                assertTrue(refresh.accepts(510, 550, 600, component));
                assertFalse(refresh.accepts(510, 550, 2500, component));
                standalone.visibility.onInvisible(standalone.id);
                standalone.visible.add(standalone.id);
                assertFalse(retained.accepts(component, standalone.id));
                assertNull(standalone.repeat());
                assertFalse(standalone.visit.hasAdmittedOwnedApp());
                standalone.overlay.chatClientForTest().close();
            }
            for (boolean protectedWindow : List.of(false, true)) {
                var photo = new ComposingControls(activity.get(), false);
                photo.field.setText("");
                assertFalse(photo.field.hasFocus());
                photo.attachScreenshot();
                var retained = photo.repeat();
                assertNotNull(retained);
                assertSame(retained, photo.repeat());
                NativeActions android = org.robolectric.shadow.api.Shadow.extract(getField(photo.screen, "session"));
                assertTrue(android.reads.isEmpty());
                AlphaFloatingOverlayController previous = getStaticField(AlphaFloatingOverlayController.class, "instance");
                setStaticField(AlphaFloatingOverlayController.class, "instance", photo.overlay);
                try {
                    long now = SystemClock.uptimeMillis();
                    setField(photo.visit, "screenRefresh", new AlphaVoiceInteractionSession.ScreenRefresh(
                        "visit", photo.app.getPackageName(), now, retained.current(), true, photo.app));
                    photo.session.onHandleAssist(fakeAssistState(photo.id, photo.app, now, now, 1, protectedWindow));
                    var descriptions = new ArrayList<AlphaNativeScreen.Description>();
                    photo.visit.describe(ScreenRead.NONE, () -> true, descriptions::add);
                    if (protectedWindow) {
                        assertFalse(photo.visit.hasAdmittedOwnedApp());
                        assertTrue(android.reads.isEmpty());
                        assertEquals(java.util.Collections.singletonList(null), descriptions);
                    } else {
                        assertTrue(descriptions.isEmpty());
                        android.reads.remove(0).reply().accept(List.of(nativeAction("calendar", "calendar-search", "field", "Search events")));
                        assertEquals(1, descriptions.size());
                        var fresh = descriptions.get(0);
                        assertEquals("calendar-search", fresh.metadata().getJSONObject("screen").getString("layer"));
                        assertTrue(fresh.current().getAsBoolean());
                        photo.visibility.onInvisible(photo.id);
                        assertFalse(fresh.current().getAsBoolean());
                    }
                    assertTrue(android.presses.isEmpty());
                } finally {
                    setStaticField(AlphaFloatingOverlayController.class, "instance", previous);
                    photo.overlay.chatClientForTest().close();
                }
            }
            var task = new ComposingControls(activity.get(), false);
            var identity = task.repeat();
            assertNotNull(identity);
            assertSame(identity, task.repeat());
            assertTrue(identity.accepts(task.app, task.id));
            assertFalse(identity.accepts(task.app, activityId()));
            assertFalse(identity.accepts(new ComponentName(task.app.getPackageName(), "Other"), task.id));
            assertFalse(new AlphaNativeScreen.ControlInstance(AlphaNativeScreen.BROWSER_ACTIVITY, task.id, () -> true)
                .accepts(AlphaNativeScreen.BROWSER_ACTIVITY, task.id));
            task.visibility.onInvisible(task.id);
            task.visible.add(task.id);
            assertFalse(identity.accepts(task.app, task.id));
            assertNull(task.repeat());
            assertFalse(task.visit.hasAdmittedOwnedApp());
            assertEquals("What controls are available?", task.field.getText().toString());
        }
    }

    @Test public void listeningKeepsTheSameSignedInstanceOnlyUntilRoleAccessIsLost() throws Exception {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var task = new ComposingControls(activity.get(), true);
            var identity = task.repeat();
            assertNotNull(identity);
            assertSame(identity, task.repeat());
            assertTrue(identity.accepts(task.app, task.id));
            task.permitted.set(false);
            assertFalse(identity.accepts(task.app, task.id));
            assertNull(task.repeat());
            task.permitted.set(true);
            assertNull(task.repeat());
            assertFalse(task.visit.hasAdmittedOwnedApp());
            assertTrue(Boolean.TRUE.equals(getField(task.overlay, "voiceListening")));
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void onlyAnExplicitAndroidDenialExplainsMissingControlsOnOlderPhones() throws Exception {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var task = new ComposingControls(activity.get(), false);
            assertEquals(AlphaScreenContextActivity.Access.HIDDEN, task.visit.screenAccess());
            task.permitted.set(false);
            assertEquals(AlphaScreenContextActivity.Access.BLOCKED, task.visit.screenAccess());
            assertFalse(task.screen.allowsForegroundObservation());
            task.permitted.set(true);
            assertEquals(AlphaScreenContextActivity.Access.HIDDEN, task.visit.screenAccess());
            task.overlay.chatClientForTest().close();
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void aKeyboardOverAssistantKeepsOnlyItsLocalRouteAndRequiresTheSameFreshVisit() throws Exception {
        var app = new ComponentName("ai.alphacompute.native.assistant", "ai.alphacompute.nativeapp.assistant.AssistantActivity");
        assertTrue(ai.alphacompute.control.AlphaControlPolicy.isBlockedTarget(app.getPackageName(), app.getClassName()));
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            for (boolean beforeTyping : List.of(false, true)) {
                var task = new ComposingControls(activity.get(), false, app);
                if (beforeTyping) task.field.setText("");
                var identity = task.repeat();
                assertNotNull(identity);
                assertTrue(task.visit.localAssistant());
                task.field.setText("Press Threads");
                assertSame(identity, task.repeat());
                assertTrue(identity.accepts(app, task.id));
                assertFalse(identity.accepts(app, activityId()));
                var refresh = new AlphaVoiceInteractionSession.ScreenRefresh("visit", app.getPackageName(), 500,
                    identity.current(), true, app);
                assertTrue(refresh.accepts(510, 550, 600, app));
                assertFalse(refresh.accepts(499, 550, 600, app));
                var generic = new ArrayList<AlphaNativeScreen.Description>();
                task.visit.describe(ScreenRead.CURRENT, () -> true, generic::add);
                assertEquals(1, generic.size());
                assertNull(generic.get(0));
                assertSame(identity, getField(task.visit, "controlsToCheck"));
                task.permitted.set(false);
                var replies = new ArrayList<String>();
                task.visit.localAssistantControl(AlphaNativeScreen.AssistantCommand.parse("Press Threads"), ScreenRead.NONE,
                    () -> true, (text, current) -> replies.add(text));
                assertEquals(List.of(AlphaNativeScreen.ASSISTANT_UNSEEN), replies);
                assertFalse(task.visit.localAssistant());
                assertFalse(task.visit.hasAdmittedOwnedApp());
                assertFalse(task.screen.foregroundAvailable());
                assertEquals("Press Threads", task.field.getText().toString());
                task.overlay.chatClientForTest().close();
            }
            var attached = new ComposingControls(activity.get(), false, app);
            assertNotNull(attached.repeat());
            attached.attachScreenshot();
            assertNull(attached.repeat());
            assertFalse(attached.visit.hasAdmittedOwnedApp());
            attached.overlay.chatClientForTest().close();
        }
    }

    @Test public void anImeWithoutAnActivityNameRetainsOnlyTheAlreadyVerifiedAssistantInstance() throws Exception {
        var assistant = new ComponentName("ai.alphacompute.native.assistant", "ai.alphacompute.nativeapp.assistant.AssistantActivity");
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            for (boolean namedFirst : List.of(false, true)) {
                var task = new ComposingControls(activity.get(), false, assistant);
                task.field.setText("");
                var initial = namedFirst ? task.repeat() : task.window("");
                assertNotNull(initial);
                task.field.setText("Press Threads");
                assertSame(initial, task.window(""));
                assertSame(initial, task.repeat());
                assertTrue(task.visit.localAssistant());
                assertTrue(initial.accepts(assistant, task.id));
                assertFalse(initial.accepts(assistant, activityId()));
                var generic = new ArrayList<AlphaNativeScreen.Description>();
                task.visit.describe(ScreenRead.CURRENT, () -> true, generic::add);
                assertEquals(1, generic.size());
                assertNull(generic.get(0));
                task.visibility.onInvisible(task.id);
                task.visible.add(task.id);
                assertNull(task.window(""));
                assertFalse(task.visit.localAssistant());
                assertFalse(task.visit.hasAdmittedOwnedApp());
                assertFalse(initial.accepts(assistant, task.id));
                assertEquals("Press Threads", task.field.getText().toString());
                task.overlay.chatClientForTest().close();
            }
        }
    }

    @Test public void anUnnamedWindowCannotSupplyAnAssistantIdentityOrTransferItFromAnotherActivity() throws Exception {
        var assistant = new ComponentName("ai.alphacompute.native.assistant", "ai.alphacompute.nativeapp.assistant.AssistantActivity");
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var other = new ComposingControls(activity.get(), false);
            assertNull(other.window(""));
            assertFalse(other.visit.hasAdmittedOwnedApp());
            other.overlay.chatClientForTest().close();
            for (String loss : List.of("unnamed", "role", "another", "changed")) {
                var task = new ComposingControls(activity.get(), false, assistant);
                switch (loss) {
                    case "unnamed" -> setField(task.overlay, "foregroundActivity", "");
                    case "role" -> task.permitted.set(false);
                    case "another" -> task.visibility.onVisible(visibleActivity());
                    case "changed" -> assertNull(task.window("other.Activity"));
                }
                assertNull(task.window(""));
                assertFalse(task.visit.localAssistant());
                assertFalse(task.visit.hasAdmittedOwnedApp());
                task.overlay.chatClientForTest().close();
            }
        }
    }

    @Test public void withdrawingConsentCancelsTheDeferredReadAndCannotBeUndoneByRestoringConsent() throws Exception {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var task = new ComposingControls(activity.get(), false);
            var identity = task.repeat();
            assertNotNull(identity);
            var replies = new ArrayList<Boolean>();
            Consumer<Boolean> reply = replies::add;
            setField(task.visit, "waitingForControls", reply);
            task.overlay.setSeeScreenEnabledForTest(false);
            task.overlay.setSeeScreenEnabledForTest(true);
            assertFalse(identity.accepts(task.app, task.id));
            assertEquals(1, replies.size());
            assertEquals(Boolean.FALSE, replies.get(0));
            assertNull(task.repeat());
            assertFalse(task.visit.hasAdmittedOwnedApp());
        }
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

    @Test public void emptySheetCanResumeAfterAnUnavailableWindowButNeverAcrossDraftsOrConsentChanges() {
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
            var first = new AlphaOverlayChatClient.ScreenSnapshot("first.app", "First", null, false, false, "old", 1, 42);
            overlay.setCapturedScreenForTest(first);

            overlay.onForegroundWindowChanged("blocked.app", "Private", false, true);
            handler.idle();
            assertNull(getField(overlay, "capturedScreen"));
            assertNull(getField(overlay, "pendingScreenRefresh"));
            overlay.onForegroundWindowChanged("second.app", "Second", false, false);
            handler.idle();
            assertNull(getField(overlay, "capturedScreen"));
            assertNotNull(getField(overlay, "pendingScreenRefresh"));
            handler.idleFor(java.time.Duration.ofMillis(250));
            assertNull(getField(overlay, "pendingScreenRefresh"));
            overlay.onForegroundWindowChanged("third.app", "Third", false, false);
            handler.idle();
            assertNotNull(getField(overlay, "pendingScreenRefresh"));
            field.setText("keep this question");
            overlay.onForegroundWindowChanged("fourth.app", "Fourth", false, false);
            handler.idle();
            field.setText("");
            overlay.onForegroundWindowChanged("fifth.app", "Fifth", false, false);
            handler.idle();
            assertNull(getField(overlay, "pendingScreenRefresh"));

            overlay.setCapturedScreenForTest(first);
            overlay.onForegroundWindowChanged("blocked.app", "Private", false, true);
            handler.idle();
            overlay.setSeeScreenEnabledForTest(false);
            overlay.setSeeScreenEnabledForTest(true);
            overlay.onForegroundWindowChanged("last.app", "Last", false, false);
            handler.idle();
            assertNull(getField(overlay, "pendingScreenRefresh"));
            assertNull(getField(overlay, "capturedScreen"));
        }
    }

    private static AlphaFloatingOverlayController switchEmptySheet(Activity host) {
        var overlay = new AlphaFloatingOverlayController(host, () -> null);
        setField(overlay, "mode", AlphaFloatingOverlayController.Mode.SHEET);
        setField(overlay, "sheetPresentation", new Object());
        setField(overlay, "foregroundPackage", "first.app");
        overlay.setSeeScreenEnabledForTest(true);
        overlay.setCapturedScreenForTest(new AlphaOverlayChatClient.ScreenSnapshot(
            "first.app", "First", null, false, false, "old", 1, 42));
        overlay.onForegroundWindowChanged("second.app", "Second", false, false);
        shadowOf(Looper.getMainLooper()).idle();
        setField(overlay, "rootView", new View(host));
        assertNull(getField(overlay, "capturedScreen"));
        assertNotNull(getField(overlay, "pendingScreenRefresh"));
        return overlay;
    }

    @Test public void missingAccessibilityWindowRetriesOnlyOnceWithoutAnotherForegroundEvent() throws Exception {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var overlay = switchEmptySheet(activity.get());
            var main = shadowOf(Looper.getMainLooper());
            try (AlphaOverlayChatClient client = getField(overlay, "chatClient")) {
                ExecutorService worker = getField(client, "worker");
                main.idleFor(java.time.Duration.ofMillis(180));
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                main.idle();
                assertNull(getField(overlay, "capturedScreen"));
                main.idleFor(java.time.Duration.ofMillis(359));
                assertNotNull(getField(overlay, "pendingScreenRefresh"));
                main.idleFor(java.time.Duration.ofMillis(1));
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                main.idle();
                assertNull(getField(overlay, "pendingScreenRefresh"));
                assertNull(getField(overlay, "capturedScreen"));
            }
        }
    }

    @Test public void onlyAnUnavailableReadMayRetryForTheSameForegroundActivity() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var next = new AlphaOverlayChatClient.ScreenSnapshot("second.app", "Second", null, false, false, "new", 1, 51);
            var unavailable = new AlphaOverlayChatClient.ScreenSnapshot("second.app", "Second", null, false, false, "", 0);
            for (boolean changed : new boolean[]{false, true}) {
                var overlay = switchEmptySheet(activity.get());
                Consumer<AlphaOverlayChatClient.ScreenSnapshot> reply = getField(overlay, "pendingScreenRefresh");
                reply.accept(unavailable);
                assertNull(getField(overlay, "capturedScreen"));
                Consumer<AlphaOverlayChatClient.ScreenSnapshot> retry = getField(overlay, "pendingScreenRefresh");
                assertNotNull(retry);
                if (changed) setField(overlay, "foregroundActivity", "Third");
                retry.accept(next);
                assertNull(getField(overlay, "pendingScreenRefresh"));
                assertSame(changed ? null : next, getField(overlay, "capturedScreen"));
            }
            for (var result : List.of(
                    new AlphaOverlayChatClient.ScreenSnapshot("second.app", "Second", null, true, false, "", 0),
                    new AlphaOverlayChatClient.ScreenSnapshot("second.app", "Second", null, false, true, "", 0),
                    new AlphaOverlayChatClient.ScreenSnapshot("other.app", "Other", null, false, false, "", 0))) {
                var overlay = switchEmptySheet(activity.get());
                Consumer<AlphaOverlayChatClient.ScreenSnapshot> reply = getField(overlay, "pendingScreenRefresh");
                reply.accept(result);
                assertNull(getField(overlay, "pendingScreenRefresh"));
                reply.accept(next);
                assertSame(result.canShare() ? null : result, getField(overlay, "capturedScreen"));
            }
        }
    }

    @Test public void typingInvalidatesAQueuedReadEvenWhenTheDraftIsClearedBeforeItReturns() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var overlay = switchEmptySheet(activity.get());
            View root = callInstanceMethod(overlay, "buildRootHierarchy", from(Context.class, activity.get()));
            setField(overlay, "rootView", root);
            Consumer<AlphaOverlayChatClient.ScreenSnapshot> reply = getField(overlay, "pendingScreenRefresh");
            reply.accept(null);
            BooleanSupplier current = getField(overlay, "pendingScreenRefresh");
            assertTrue(current.getAsBoolean());
            EditText field = getField(overlay, "inputField");
            field.setText("my question");
            assertFalse(current.getAsBoolean());
            assertNull(getField(overlay, "pendingScreenRefresh"));
            assertNull(getField(overlay, "followingPresentation"));
            assertEquals("my question", field.getText().toString());
            field.setText("");
            reply.accept(new AlphaOverlayChatClient.ScreenSnapshot("second.app", "Second", null, false, false, "late", 1, 51));
            assertNull(getField(overlay, "capturedScreen"));
            assertNull(getField(overlay, "pendingScreenRefresh"));
        }
    }

    @Test public void onlyAPublishedBrowserPageCanSeedFollowingWithoutAWindow() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var host = activity.get();
            for (long publication : new long[]{0, 17}) {
                var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host));
                setField(overlay, "mode", AlphaFloatingOverlayController.Mode.SHEET);
                setField(overlay, "sheetPresentation", new Object());
                setField(overlay, "foregroundPackage", AlphaIpcContract.NATIVE_BROWSER_PACKAGE);
                overlay.setSeeScreenEnabledForTest(true);
                var page = new AlphaOverlayChatClient.BrowserPageSnapshot("tab", "rev", "https://example.org/",
                    "Public", 1L, "page", false, publication);
                overlay.setCapturedScreenForTest(new AlphaOverlayChatClient.ScreenSnapshot(
                    AlphaIpcContract.NATIVE_BROWSER_PACKAGE, "Browser", page.url(), false, false, "", 1, true, page, ""));
                overlay.onForegroundWindowChanged("next.app", "Next", false, false);
                shadowOf(Looper.getMainLooper()).idle();
                assertNull(getField(overlay, "capturedScreen"));
                assertEquals(publication > 0, getField(overlay, "pendingScreenRefresh") != null);
                overlay.setSeeScreenEnabledForTest(false);
            }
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
            assertEquals(BuildConfig.DEBUG, output.toString().contains("screenMatched=true screenWindow=true screenRestricted=false"));
            assertEquals(BuildConfig.DEBUG, output.toString().contains("composerBusy=true attachments=0"));
            assertEquals(BuildConfig.DEBUG, output.toString().contains("recorderStarted=false recorderReleased=true handoffConfirmed=false"));
            assertEquals(BuildConfig.DEBUG, output.toString().contains("voiceGeneration="));
            assertEquals(BuildConfig.DEBUG, output.toString().contains("handoffPending=false turnGeneration="));
            assertEquals(BuildConfig.DEBUG && BuildConfig.ALPHA_CORE_HEADLESS, output.toString().contains("dockStopPending="));
            setField(overlay, "foregroundPackage", "other.app");
            output.getBuffer().setLength(0);
            overlay.dumpState(writer);
            assertFalse(output.toString().contains("screenCurrent=true"));
            assertFalse(output.toString().contains("screenMatched=true"));
            overlay.setCapturedScreenForTest(new AlphaOverlayChatClient.ScreenSnapshot(
                "other.app", "private label", null, true, false, "", 0));
            output.getBuffer().setLength(0);
            overlay.dumpState(writer);
            assertEquals(BuildConfig.DEBUG, output.toString().contains("screenMatched=true screenWindow=false screenRestricted=true"));
            assertFalse(output.toString().contains("private"));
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
                SystemClock.uptimeMillis() + 1000L, null, null, null);
            setField(overlay, "assistEntry", request);
            assertNull(overlay.takeAssistEntry("other"));
            assertEquals(AlphaFloatingOverlayController.PillAction.TALK, AlphaVoiceInteractionSession.activation(overlay.takeAssistEntry("once")));
            assertNull(overlay.takeAssistEntry("once"));
            setField(overlay, "assistEntry", request);
            overlay.onResidentChanged();
            assertNull(overlay.takeAssistEntry("once"));
            setField(overlay, "assistEntry", new AlphaFloatingOverlayController.AssistEntry("old",
                AlphaFloatingOverlayController.AssistSource.TRUSTED, AlphaFloatingOverlayController.PillAction.SEND,
                SystemClock.uptimeMillis(), null, "stale", null));
            assertNull(overlay.takeAssistEntry("old"));
        } finally {
            host.pause().stop().destroy();
        }
    }

    // spec/app/voice/index.md, "The floating pill respects the sheet's draft and the active reading"
    @Test
    @Config(shadows = AlphaOverlayChatClientVoiceTest.FrameworkResultReceiver.class)
    public void protectedForegroundDiscardsQueuedAndIncomingWordsWhileOrdinaryRefusalReturnsTheDraft() {
        var host = Robolectric.buildActivity(Activity.class).setup();
        var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host.get()));
        var handler = shadowOf(Looper.getMainLooper());
        var restored = new ArrayList<String>();
        var releases = new java.util.concurrent.atomic.AtomicInteger();
        var client = overlay.chatClientForTest();
        var calls = new ArrayList<String>();
        client.setSpeechDispatchForTest((plugin, method, id, options, resolve, reject) -> {
            calls.add(method);
            return true;
        });
        try {
            overlay.onForegroundWindowChanged(AlphaFloatingOverlayController.NATIVE_OVERLAY_PACKAGE, "Sheet", false, false);
            handler.idle();
            var queued = new AlphaVoiceContinuation.Sender(releases::incrementAndGet, restored::add);
            overlay.continueVoiceFromHandoff("alpha-overlay", "", "partial", false, queued.transport(), true,
                () -> true, () -> true);
            handler.idle();
            if (BuildConfig.ALPHA_CORE_HEADLESS) {
                assertNotNull(getField(overlay, "pendingVoiceHandoff"));
                assertEquals(0, releases.get());
            } else {
                assertNull(getField(overlay, "pendingVoiceHandoff"));
                assertEquals(1, releases.get());
                assertEquals(java.util.Collections.singletonList(null), restored);
                restored.clear();
            }
            overlay.onForegroundWindowChanged("private.app", "Login", true, false);
            handler.idle();
            assertNull(getField(overlay, "pendingVoiceHandoff"));
            assertEquals(1, releases.get());
            queued.complete("late");

            var incoming = new AlphaVoiceContinuation.Sender(releases::incrementAndGet, restored::add);
            incoming.complete("private");
            overlay.continueVoiceFromHandoff("alpha-overlay-draft", "", "part", false, incoming.transport(), true,
                () -> true, () -> true);
            handler.idle();
            overlay.onForegroundWindowChanged("another.app", "Editor", false, false);
            handler.idleFor(java.time.Duration.ofSeconds(6));
            assertTrue(restored.isEmpty());
            assertTrue(calls.isEmpty());
            assertFalse(client.isSpeakerMuted());

            var refused = new AlphaVoiceContinuation.Sender(releases::incrementAndGet, restored::add);
            refused.complete("draft");
            overlay.continueVoiceFromHandoff("alpha-overlay", "", "part", false, refused.transport(), false,
                () -> false, () -> true);
            handler.idle();
            assertEquals(List.of("draft"), restored);
            assertEquals(3, releases.get());
        } finally {
            client.close();
            host.pause().stop().destroy();
        }
    }

    @Test public void splitVoiceTransferWaitsForNextWindowAndStopsAtDismissalOrOwnerChange() {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var host = Robolectric.buildActivity(Activity.class).setup();
        var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host.get()));
        AlphaOverlayChatClient client = getField(overlay, "chatClient");
        var calls = new ArrayList<String>();
        client.setSpeechDispatchForTest((plugin, method, id, options, resolve, reject) -> {
            if (AlphaOverlayChatClientVoiceTest.answerDeviceDecoder(method, resolve)) return true;
            calls.add(method);
            if ("cancelRecording".equals(method)) resolve.accept(new JSONObject());
            return true;
        });
        var handler = shadowOf(Looper.getMainLooper());
        var sameOwner = new AtomicBoolean(true);
        Runnable enterSplit = () -> {
            overlay.onForegroundWindowChanged(AlphaFloatingOverlayController.NATIVE_OVERLAY_PACKAGE, "Sheet", false, false);
            handler.idle();
            overlay.continueVoiceFromHandoff("alpha-overlay", "", "part", false, null, true, sameOwner::get, sameOwner::get);
        };
        Runnable enterOther = () -> {
            overlay.onForegroundWindowChanged("another.app", "Editor", false, false);
            handler.idle();
        };
        try {
            enterSplit.run();
            assertEquals(List.of(), calls);
            assertFalse(client.isSpeakerMuted());
            enterOther.run();
            enterOther.run();
            assertEquals(List.of("startRecording"), calls);
            assertTrue(client.isSpeakerMuted());
            client.stopActiveVoiceSession();
            calls.clear();

            overlay.onForegroundWindowChanged(AlphaFloatingOverlayController.NATIVE_OVERLAY_PACKAGE, "Sheet", false, false);
            handler.idle();
            overlay.continueVoiceFromHandoff("alpha-overlay-draft", "", "part", false, () -> true);
            assertEquals(List.of(), calls);
            enterOther.run();
            assertEquals(List.of("startRecording"), calls);
            assertTrue(client.isSpeakerMuted());
            client.stopActiveVoiceSession();
            assertFalse(client.toggleSpeakerMuted());
            calls.clear();

            enterSplit.run();
            overlay.collapseToPill();
            enterOther.run();
            assertEquals(List.of(), calls);
            enterSplit.run();
            overlay.onResidentChanged();
            enterOther.run();
            assertEquals(List.of(), calls);
            enterSplit.run();
            overlay.onForegroundWindowChanged("protected", "Login", true, false);
            enterOther.run();
            assertEquals(List.of(), calls);
            enterSplit.run();
            sameOwner.set(false);
            enterOther.run();
            assertEquals(List.of(), calls);
            assertFalse(client.isSpeakerMuted());
            sameOwner.set(true);
            enterSplit.run();
            handler.idleFor(java.time.Duration.ofMillis(AlphaFloatingOverlayController.PENDING_EXPAND_TTL_MS));
            enterOther.run();
            assertEquals(List.of(), calls);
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

    // spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
    @Test public void signedAppAskKeepsItsOriginalDeadlineAndSessionUntilTheSheetOpens() {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
        var handler = shadowOf(Looper.getMainLooper());
        var owner = new ai.alphacompute.alphaphone.AlphaAgentService.Session(8L, "owner");
        var next = new ai.alphacompute.alphaphone.AlphaAgentService.Session(9L, "owner");
        var current = new AtomicReference<>(owner);
        var overlay = new AlphaFloatingOverlayController(app, current::get);
        try {
            overlay.chatClientForTest().configureAgentForTest(() -> null, () -> {}, ready -> () -> {}, 15_000L, 200L);
            handler.idleFor(java.time.Duration.ofSeconds(5));
            var almostExpired = new AlphaFloatingOverlayService.AppAsk(SystemClock.elapsedRealtime() - 4_900L, owner);
            setField(overlay, "assistEntry", new AlphaFloatingOverlayController.AssistEntry("request",
                AlphaFloatingOverlayController.AssistSource.TRUSTED, AlphaFloatingOverlayController.PillAction.SEND,
                SystemClock.uptimeMillis() + 1_500L, null, "stale", almostExpired));
            assertTrue(overlay.hasAssistEntry("request"));
            handler.idleFor(java.time.Duration.ofMillis(101));
            assertNull(overlay.takeAssistEntry("request"));
            overlay.cancelAssistEntry();

            var fresh = new AlphaFloatingOverlayService.AppAsk(SystemClock.elapsedRealtime(), owner);
            overlay.askFromApp("queued", false, fresh);
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertTrue(overlay.hasPendingExpand());
            current.set(next);
            overlay.attachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertFalse(overlay.hasPendingExpand());
            assertFalse(overlay.isSheetExpanded());
            assertFalse(overlay.isTurnInFlight());

            current.set(owner);
            overlay.askFromApp("old account", false, fresh);
            current.set(new ai.alphacompute.alphaphone.AlphaAgentService.Session(8L, "other"));
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertFalse(overlay.isSheetExpanded());
            assertFalse(overlay.isTurnInFlight());
            current.set(owner);
            overlay.askFromApp(null, false, fresh);
            handler.idleFor(java.time.Duration.ofMillis(32));
            assertTrue(overlay.isSheetExpanded());
            EditText editor = getField(overlay, "inputField");
            assertEquals("", editor.getText().toString());
        } finally {
            overlay.collapseToPill();
            overlay.detachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            overlay.chatClientForTest().close();
            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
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
        request.putExtra(AlphaVoiceContinuation.EXTRA_SPEAKER_MUTED, true);
        assertTrue(AlphaFloatingOverlayService.acceptsVoiceHandoff(request, serving, 6_000L));
        request.putExtra(AlphaVoiceContinuation.EXTRA_SPEAKER_MUTED, false);
        assertTrue(AlphaFloatingOverlayService.acceptsVoiceHandoff(request, serving, 6_000L));
        request.putExtra(AlphaVoiceContinuation.EXTRA_SPEAKER_MUTED, "false");
        assertFalse(AlphaFloatingOverlayService.acceptsVoiceHandoff(request, serving, 6_000L));
        request.removeExtra(AlphaVoiceContinuation.EXTRA_SPEAKER_MUTED);
        request.putExtra("handoff_source", "unknown");
        assertFalse(AlphaFloatingOverlayService.acceptsVoiceHandoff(request, serving, 6_000L));
        request.putExtra("handoff_source", "alpha-overlay-draft");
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
                List.of("phone-recents", "phone-contacts", "phone-voicemail"), "phone-keypad"),
            new SearchLists("messages", new ComponentName("ai.alphacompute.native.messages", "ai.alphacompute.nativeapp.messages.MessagesActivity"),
                List.of("messages-list"), "messages-thread"));
        for (var surface : lists) {
            for (String layer : surface.shown()) {
                var clear = nativeAction(surface.view(), layer, "button", "Clear search");
                clear.getExtras().putString("value", "Private query");
                assertNull(AlphaNativeScreen.Offer.parse(surface.component(), List.of(clear), 1));
                clear.getExtras().remove("value");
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

    @Test public void readsNativeNotesCardsAndOnlyMountedControlsFromCoveredLayers() throws Exception {
        var standalone = new ComponentName("ai.alphacompute.notes", AlphaSuitePolicy.SUITE_ACTIVITY);
        var labels = new Bundle();
        labels.putString(SuiteScreenObservation.LABELS, "[\"Notes\",\"New note\"]");
        var host = new DirectAction.Builder(SuiteScreenObservation.ACTION).setExtras(labels).build();
        var labelsOnly = AlphaNativeScreen.Offer.parse(standalone, List.of(host), 1);
        assertEquals("Notes\nNew note", labelsOnly.summary());
        assertEquals("Notes\n\nI don’t see any matching controls on this screen.",
            labelsOnly.summary(AlphaIpcContract.screenRead("Which panel is open?"), "Notes"));
        var notes = new ComponentName("ai.alphacompute.native.notes", "ai.alphacompute.nativeapp.notes.NotesActivity");
        var sibling = new ComponentName(notes.getPackageName(), "ai.alphacompute.nativeapp.notes.OtherActivity");
        var list = "notes-list";
        var options = "notes-list-options";
        var showOptions = nativeAction("notes", list, "button", "Notes options");
        var search = nativeAction("notes", list, "button", "Search notes");
        assertNotNull(AlphaNativeScreen.Offer.parse(notes, List.of(showOptions, search), 1));
        assertNotNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", list, "button", "Close search"),
            nativeAction("notes", list, "field", "Search your notes")), 1));
        var select = nativeAction("notes", options, "button", "Select");
        var folder = nativeAction("notes", options, "button", "New folder");
        var deleted = nativeAction("notes", options, "button", "Recently deleted");
        assertEquals(2, AlphaNativeScreen.Offer.parse(notes, List.of(folder, deleted), 1).actions().size());
        for (String label : List.of("Grid view", "List view")) {
            var change = nativeAction("notes", options, "button", label);
            var popup = AlphaNativeScreen.Offer.parse(notes, List.of(change), 1);
            assertEquals("Notes options", popup.text());
            assertEquals(1, popup.actions().size());
            var full = AlphaNativeScreen.Offer.parse(notes, List.of(select, folder, deleted, change), 1);
            assertEquals(4, full.actions().size());
            assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(change, search), 1));
            assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", list, "button", label)), 1));
        }
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", options, "button", "Grid view"),
            nativeAction("notes", options, "button", "List view")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", options, "button", "Recently deleted (2)")), 1));
        var done = nativeAction("notes", "notes-selection", "button", "Done");
        assertEquals("Select notes", AlphaNativeScreen.Offer.parse(notes, List.of(done), 1).text());
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(done, select), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", "notes-selection", "button", "Delete")), 1));
        var heading = nativeAction("notes", "notes-trash", "heading", "Recently deleted");
        var trash = AlphaNativeScreen.Offer.parse(notes, List.of(heading), 1);
        assertEquals("Recently deleted", trash.summary());
        assertTrue(trash.actions().isEmpty());
        JSONObject trashMetadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, trash));
        assertFalse(trashMetadata.getJSONObject("screen").getBoolean("truncated"));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(heading, deleted), 1));
        var closeTrash = nativeAction("notes", "notes-trash", "button", "Close recently deleted");
        assertEquals("Recently deleted", AlphaNativeScreen.Offer.parse(notes, List.of(closeTrash), 1).text());
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(closeTrash, heading), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(closeTrash, nativeAction("notes", "notes-trash", "button", "Empty trash")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", "notes-trash", "button", "Recently deleted")), 1));
        heading.getExtras().putString("text", "Private note");
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(heading), 1));

        var draft = "notes-folder-draft";
        var name = nativeAction("notes", draft, "field", "Folder name");
        var cancel = nativeAction("notes", draft, "button", "Cancel");
        var dialog = AlphaNativeScreen.Offer.parse(notes, List.of(name, cancel), 1);
        assertEquals("New folder", dialog.text());
        assertEquals("New folder is open in Notes. Field “Folder name”.",
            dialog.summary(AlphaIpcContract.screenRead("Which panel is open and which fields are on it?"), "Notes"));
        JSONObject metadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, dialog));
        var controls = metadata.getJSONObject("screen").getJSONArray("controls");
        assertEquals(2, controls.length());
        for (int index = 0; index < controls.length(); index++) {
            assertEquals("destructive", controls.getJSONObject(index).getString("consequence"));
            assertFalse(controls.getJSONObject(index).has("value"));
        }
        var input = new JSONObject().put("lease", "00000000-0000-4000-8000-000000000001")
            .put("role", "field").put("label", "Folder name");
        for (String value : List.of("", "a".repeat(48))) {
            assertNotNull(dialog.measured(AlphaNativeScreen.Operation.parse(input.put("value", value))));
        }
        for (String value : List.of("a".repeat(49), "one\ntwo", "one\ttwo")) {
            assertNull(dialog.measured(AlphaNativeScreen.Operation.parse(input.put("value", value))));
        }
        assertNull(AlphaNativeScreen.Offer.parse(sibling, List.of(name, cancel), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(name, nativeAction("notes", draft, "button", "Create")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", draft, "button", "Folder name")), 1));
        cancel.getExtras().putLong("revision", 2);
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(name, cancel), 1));
        name.getExtras().putString("value", "Private draft");
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(name), 1));

        var openFirst = nativeAction("notes", list, "button", "Open note in position 1");
        var openSecond = nativeAction("notes", list, "button", "Open note in position 2");
        var openFolder = nativeAction("notes", list, "button", "Open folder in position 100");
        assertEquals(2, AlphaNativeScreen.Offer.parse(notes, List.of(openFolder, openSecond), 1).actions().size());
        assertNotNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", list, "button", "Clear folder filter"),
            nativeAction("notes", list, "button", "Show all notes")), 1));
        for (String suffix : List.of("0", "01", "101", "Payroll")) {
            assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", list, "button", "Open folder in position " + suffix)), 1));
        }
        openFolder.getExtras().putString("folderId", "private");
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(openFolder), 1));
        openSecond.getExtras().putString("text", "Private note title");
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(openSecond), 1));
        openSecond.getExtras().remove("text");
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
        for (String source : List.of("notes-editor", menu)) {
            var move = AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", source, "button", "Move to folder")), 1);
            JSONObject moveMetadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, move));
            assertFalse(moveMetadata.getJSONObject("screen").getJSONArray("controls").getJSONObject(0).has("consequence"));
        }
        var closeMove = nativeAction("notes", "notes-move", "button", "Close move to folder");
        assertEquals("Move to folder", AlphaNativeScreen.Offer.parse(notes, List.of(closeMove), 1).text());
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(closeMove, nativeAction("notes", "notes-move", "button", "Private folder")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(closeMove, showOptions), 1));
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
        var recording = "notes-recording-active";
        var review = "notes-recording-discard-review";
        var pause = nativeAction("notes", recording, "button", "Pause");
        var resume = nativeAction("notes", recording, "button", "Resume");
        var keep = nativeAction("notes", review, "button", "Keep");
        for (var change : List.of(pause, resume)) {
            assertEquals("Voice recording", AlphaNativeScreen.Offer.parse(notes, List.of(change), 1).text());
            assertNull(AlphaNativeScreen.Offer.parse(sibling, List.of(change), 1));
        }
        assertEquals("Discard this recording?", AlphaNativeScreen.Offer.parse(notes, List.of(keep), 1).text());
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(pause, resume), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(keep, pause), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", recording, "field", "Pause")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", review, "button", "Resume")), 1));
        for (String denied : List.of("Discard", "Stop recording", "Record voice", "Private note title")) {
            assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", recording, "button", denied)), 1));
            assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", review, "button", denied)), 1));
        }
        var analysis = "notes-editor-analysis";
        var dismiss = nativeAction("notes", analysis, "button", "Close note analysis");
        dismiss.getExtras().putString("text", "Private synthetic note analysis");
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(dismiss), 1));
        dismiss.getExtras().remove("text");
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
        var allCalls = nativeAction("phone", recents, "selected", "All calls");
        var missed = nativeAction("phone", recents, "button", "Missed");
        var selectedMissed = nativeAction("phone", recents, "selected", "Missed");
        var allButton = nativeAction("phone", recents, "button", "All calls");
        var openKeypad = nativeAction("phone", recents, "button", "Keypad");
        var filtered = AlphaNativeScreen.Offer.parse(phone, List.of(openKeypad, allCalls, missed), 1);
        assertNotNull(filtered);
        assertTrue(filtered.summary().contains("Keypad, All calls (selected), Missed"));
        assertTrue(AlphaNativeScreen.Offer.parse(phone, List.of(allButton, selectedMissed), 1)
            .summary().contains("All calls, Missed (selected)"));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(allCalls, selectedMissed), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(allButton, missed), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(missed), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(allCalls, missed, missed), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", keypad, "selected", "All calls")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(sibling, List.of(allCalls, missed), 1));
        var tabs = List.of("Recents", "Contacts", "Keypad", "Voicemail");
        for (String layer : List.of(recents, "phone-contacts", keypad, "phone-voicemail")) {
            var navigation = tabs.stream().map(label -> nativeAction("phone", layer, "button", label)).toList();
            var offer = AlphaNativeScreen.Offer.parse(phone, navigation, 1);
            assertNotNull(offer);
            assertEquals(tabs.size(), offer.actions().size());
        }
        for (String label : List.of("Play", "Delete", "Call", "Backspace", "New contact")) {
            assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", "phone-voicemail", "button", label)), 1));
        }
        var keys = new ArrayList<DirectAction>();
        for (String tab : tabs) keys.add(nativeAction("phone", keypad, "button", tab));
        for (String label : List.of("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "#", "Backspace")) {
            keys.add(nativeAction("phone", keypad, "button", label));
        }
        keys.add(add);
        var keypadOffer = AlphaNativeScreen.Offer.parse(phone, keys, 1);
        assertEquals(18, keypadOffer.actions().size());
        assertEquals("Keypad", keypadOffer.text());
        assertTrue(keypadOffer.summary().contains("Add to contacts"));
        var recentsOffer = AlphaNativeScreen.Offer.parse(phone, List.of(save), 1);
        assertEquals("Recent calls\n\nVisible controls include Save.", recentsOffer.summary());
        var expand = nativeAction("phone", recents, "button", "Expand recent call in position 1");
        var collapse = nativeAction("phone", recents, "button", "Collapse recent call in position 60");
        assertNotNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", recents, "button", "Expand recent call in position 61")), 1));
        var positions = AlphaNativeScreen.Offer.parse(phone, List.of(save, expand, collapse), 1);
        assertEquals(3, positions.actions().size());
        assertTrue(positions.summary().contains("Expand recent call in position 1"));
        assertTrue(positions.summary().contains("Collapse recent call in position 60"));
        for (String label : List.of("Expand recent call in position 0", "Expand recent call in position 01",
            "Expand recent call in position 1000000000", "Collapse recent call in position 60 private", "Expand recent call in position 1 ")) {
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
        assertNotNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", "phone-contacts", "button", "Open favorite contact in position 999999999")), 1));
        for (String label : List.of("Open contact in position 0", "Open contact in position 01", "Open favorite contact in position 1000000000",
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
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(phoneField), 1));
        phoneField.getExtras().remove("value");
        phoneField.getExtras().remove("text");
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

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void readsOnlyFixedPositionsForTheSignedNativeMessagesList() throws Exception {
        var messages = new ComponentName("ai.alphacompute.native.messages", "ai.alphacompute.nativeapp.messages.MessagesActivity");
        String list = "messages-list";
        String position = "Open conversation in position 1";
        var opener = nativeAction("messages", list, "button", position);
        var conversations = nativeAction("messages", list, "button", "Load earlier conversations");
        var offer = AlphaNativeScreen.Offer.parse(messages, List.of(
            nativeAction("messages", list, "field", "Search messages"), opener,
            nativeAction("messages", list, "button", "Open conversation in position 61"), conversations), 1);
        assertNotNull(offer);
        JSONObject observation = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, offer));
        var control = observation.getJSONObject("screen").getJSONArray("controls").getJSONObject(1);
        assertEquals(position, control.getString("label"));
        assertEquals("button", control.getString("role"));
        assertFalse(control.has("value"));
        assertFalse(control.has("consequence"));
        var earlierList = observation.getJSONObject("screen").getJSONArray("controls").getJSONObject(3);
        assertEquals("Load earlier conversations", earlierList.getString("label"));
        assertFalse(earlierList.has("consequence"));
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(nativeAction("messages", list, "button", "Load earlier messages")), 1));
        conversations.getExtras().putString("sender", "private");
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(conversations), 1));
        for (String label : List.of("Open conversation in position 0", "Open conversation in position 01",
            "Open conversation in position 1000000000", "Open conversation in position 1 ", "Open conversation in position 1 private")) {
            assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(nativeAction("messages", list, "button", label)), 1));
        }
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(opener, opener), 1));
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(nativeAction("messages", list, "field", position)), 1));
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(nativeAction("messages", "messages-thread", "button", position)), 1));
        assertNull(AlphaNativeScreen.Offer.parse(new ComponentName("ai.alphacompute.messages", messages.getClassName()), List.of(opener), 1));
        opener.getExtras().putString("text", "Private sender and message");
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(opener), 1));

        String thread = "messages-thread";
        var earlier = nativeAction("messages", thread, "button", "Load earlier messages");
        var goBack = nativeAction("messages", thread, "button", "Back");
        var opened = AlphaNativeScreen.Offer.parse(messages, List.of(
            goBack, nativeAction("messages", thread, "button", "Attach"),
            nativeAction("messages", thread, "field", "Text message"), earlier), 2);
        assertNotNull(opened);
        JSONObject openedObservation = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, opened));
        var openedControls = openedObservation.getJSONObject("screen").getJSONArray("controls");
        assertEquals("destructive", openedControls.getJSONObject(0).getString("consequence"));
        assertFalse(openedControls.getJSONObject(1).has("consequence"));
        assertEquals("destructive", openedControls.getJSONObject(2).getString("consequence"));
        assertEquals("Load earlier messages", openedControls.getJSONObject(3).getString("label"));
        assertFalse(openedControls.getJSONObject(3).has("consequence"));
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(goBack,
            nativeAction("messages", thread, "button", "Load earlier conversations")), 2));
        earlier.getExtras().putString("thread", "private");
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(goBack, earlier), 2));
        var back = AlphaNativeScreen.Operation.parse(new JSONObject().put("lease", "00000000-0000-4000-8000-000000000001")
            .put("role", "button").put("label", "Back"));
        assertNotNull(back);
        assertEquals("Press “Back”", back.draftReviewTitle());
        assertEquals("Messages\n\nGoing back can discard the current unsent reply.", back.draftReviewDetail("messages", thread));
    }

    // spec/app/signal/index.md, "The signed Signal activity offers the labels of its current ordinary view and keeps message changes behind review"
    @Test public void readsOnlyTheCurrentSignalControlsAndKeepsDraftsForReview() throws Exception {
        var signal = new ComponentName("ai.alphacompute.native.signal", "ai.alphacompute.nativeapp.signal.SignalActivity");
        String chats = "signal-chats";
        var search = nativeAction("signal", chats, "field", "Search Signal");
        var list = AlphaNativeScreen.Offer.parse(signal, List.of(search, nativeAction("signal", chats, "button", "Unread")), 1);
        assertNotNull(list);
        assertTrue(list.summary().contains("Search Signal"));
        assertTrue(AlphaNativeScreen.isOwnedScreenPackage(signal.getPackageName()));
        assertNull(AlphaNativeScreen.Offer.parse(new ComponentName(signal.getPackageName(), "OtherActivity"), List.of(search), 1));
        assertNull(AlphaNativeScreen.Offer.parse(signal, List.of(nativeAction("signal", "signal-link", "field", "Search Signal")), 1));

        String thread = "signal-conversation";
        for (String label : List.of("Refresh", "Sync from phone", "Archived", "Note to Self", "Unlink Signal")) {
            assertNull(AlphaNativeScreen.Offer.parse(signal, List.of(nativeAction("signal", chats, "button", label)), 1));
        }
        for (String label : List.of("All", "Unread", "Groups", "Requests")) {
            assertNotNull(AlphaNativeScreen.Offer.parse(signal, List.of(search, nativeAction("signal", chats, "button", label),
                nativeAction("signal", chats, "button", "Clear search")), 1));
            assertNull(AlphaNativeScreen.Offer.parse(signal, List.of(nativeAction("signal", thread, "button", label)), 2));
        }
        var draft = nativeAction("signal", thread, "field", "Signal message");
        draft.getExtras().putString("value", "private draft");
        assertNull(AlphaNativeScreen.Offer.parse(signal, List.of(draft), 1));
        draft.getExtras().remove("value");
        var open = AlphaNativeScreen.Offer.parse(signal, List.of(draft,
            nativeAction("signal", thread, "field", "Search messages in chat"),
            nativeAction("signal", thread, "button", "Back to chats"),
            nativeAction("signal", thread, "button", "Clear search")), 2);
        assertNotNull(open);
        JSONObject description = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, open));
        var controls = description.getJSONObject("screen").getJSONArray("controls");
        assertEquals("destructive", controls.getJSONObject(0).getString("consequence"));
        assertFalse(controls.getJSONObject(1).has("consequence"));
        assertEquals("destructive", controls.getJSONObject(2).getString("consequence"));
        assertFalse(description.toString().contains("private draft"));
        assertFalse(open.summary().contains("private draft"));
        for (String label : List.of("Send", "Approve", "Unlink Signal", "AI Draft Reply")) {
            assertNull(AlphaNativeScreen.Offer.parse(signal, List.of(draft, nativeAction("signal", thread, "button", label)), 2));
        }
    }

    @Implements(VoiceInteractionSession.class)
    public static final class NativeActions {
        record Read(CancellationSignal signal, Consumer<List<DirectAction>> reply) {}
        final List<Read> reads = new ArrayList<>();
        final List<DirectAction> presses = new ArrayList<>();
        String lastValue;

        @Implementation protected void requestDirectActions(VoiceInteractionSession.ActivityId activity,
            CancellationSignal signal, Executor executor, Consumer<List<DirectAction>> reply) {
            reads.add(new Read(signal, reply));
        }

        @Implementation protected void performDirectAction(DirectAction action, Bundle args,
            CancellationSignal signal, Executor executor, Consumer<Bundle> reply) {
            presses.add(action);
            lastValue = args.getString(SuiteScreenObservation.VALUE);
            Bundle result = new Bundle();
            result.putString(SuiteScreenObservation.STATUS, "applied");
            reply.accept(result);
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Config(shadows = NativeActions.class)
    @Test public void keepsTheSelectedNoteCurrentThroughTheWorkerReadAndPress() throws Exception {
        enum Withdrawal { BEFORE_READ, BEFORE_PRESS, NEVER }
        try (var host = Robolectric.buildActivity(Activity.class).setup()) {
            var notes = new ComponentName("ai.alphacompute.native.notes", "ai.alphacompute.nativeapp.notes.NotesActivity");
            var task = new ComposingControls(host.get(), false, notes);
            NativeActions actions = org.robolectric.shadow.api.Shadow.extract(getField(task.screen, "session"));
            var service = Robolectric.buildService(ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService.class).create();
            int caller = android.os.Binder.getCallingUid();
            try {
                var registry = ai.alphacompute.ipc.IAlphaContextRegistry.Stub.asInterface(service.get().onBind(new Intent()));
                int notesUid = 20402;
                shadowOf(host.get().getPackageManager()).setPackagesForUid(notesUid, notes.getPackageName());
                var token = new android.os.Binder();
                long resumed = SystemClock.elapsedRealtimeNanos();
                for (Withdrawal withdrawal : Withdrawal.values()) {
                    String visit = java.util.UUID.randomUUID().toString();
                    var more = nativeAction("notes", "notes-editor", "button", "More options");
                    more.getExtras().putString("selectionVisit", visit);
                    String snapshot = """
                        {"source":"native","screen":"editor","meta":{"selectionVisit":"%s"},"focusedEntityId":"note-42",
                         "selectedObject":{"kind":"saved-note","id":"note-42","revision":"1700000000"}}
                        """.formatted(visit);
                    org.robolectric.shadows.ShadowBinder.setCallingUid(notesUid);
                    assertTrue(registry.publishForegroundContext(token, resumed, "notes", "/notes/note-42", snapshot, false, 30_000L));
                    org.robolectric.shadows.ShadowBinder.setCallingUid(caller);
                    var description = new AtomicReference<AlphaNativeScreen.Description>();
                    task.visit.describe(ScreenRead.CURRENT, () -> true, description::set);
                    actions.reads.remove(0).reply().accept(List.of(more));
                    assertEquals("note-42", description.get().metadata().getJSONObject("observation").getJSONObject("selectedObject").getString("id"));
                    var reply = new AtomicReference<JSONObject>();
                    if (withdrawal == Withdrawal.NEVER) {
                        var previous = description.getAndSet(null);
                        task.screen.invalidate(task.id);
                        assertFalse(previous.current().getAsBoolean());
                        task.screen.read(previous, () -> true, reply::set);
                        assertEquals(0, reply.getAndSet(null).length());
                        assertTrue(actions.reads.isEmpty());
                        task.visit.describe(ScreenRead.CURRENT, () -> true, description::set);
                        actions.reads.remove(0).reply().accept(List.of(more));
                        assertNotNull(description.get());
                        task.screen.read(previous, () -> true, reply::set);
                        assertEquals(0, reply.getAndSet(null).length());
                        assertTrue(actions.reads.isEmpty());
                    }
                    if (withdrawal != Withdrawal.BEFORE_READ) task.screen.read(description.get(), () -> true, reply::set);
                    if (withdrawal != Withdrawal.NEVER) {
                        org.robolectric.shadows.ShadowBinder.setCallingUid(notesUid);
                        assertTrue(registry.clearForegroundContext(token, resumed, false));
                        org.robolectric.shadows.ShadowBinder.setCallingUid(caller);
                        assertFalse(description.get().current().getAsBoolean());
                    }
                    if (withdrawal == Withdrawal.BEFORE_READ) {
                        task.screen.read(description.get(), () -> true, reply::set);
                        assertNotNull(reply.get());
                        assertFalse(reply.get().has("screen"));
                        assertTrue(actions.reads.isEmpty());
                        continue;
                    }
                    var screen = reply.get().getJSONObject("screen");
                    var selected = screen.getJSONObject("selectedObject");
                    assertEquals("saved-note", selected.getString("kind"));
                    assertEquals("note-42", selected.getString("id"));
                    assertEquals("1700000000", selected.getString("revision"));
                    assertFalse(screen.toString().contains(visit));
                    if (withdrawal == Withdrawal.NEVER) {
                        task.screen.read(description.get(), () -> true, reply::set);
                        assertEquals(0, reply.get().length());
                        assertTrue(actions.reads.isEmpty());
                    }
                    var press = new JSONObject().put("lease", screen.getString("lease")).put("role", "button").put("label", "More options");
                    var results = new ArrayList<Boolean>();
                    task.screen.perform(press, null, () -> null, ignored -> false, () -> true, results::add, () -> results.add(null));
                    assertEquals(List.of(withdrawal == Withdrawal.NEVER), results);
                    assertEquals(withdrawal == Withdrawal.NEVER ? List.of(more) : List.of(), actions.presses);
                }
                var ordinary = new AtomicReference<JSONObject>();
                task.screen.read(null, () -> true, ordinary::set);
                actions.reads.remove(0).reply().accept(List.of(nativeAction("notes", "notes-editor", "button", "More options")));
                assertTrue(ordinary.get().has("screen"));
            } finally {
                org.robolectric.shadows.ShadowBinder.setCallingUid(caller);
                service.destroy();
                task.overlay.chatClientForTest().close();
            }
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Config(shadows = NativeActions.class)
    @Test public void readsNativeBrowserControlsOnlyOnTheirMountedLayer() throws Exception {
        assertTrue(AlphaNativeScreen.BrowserCommand.readsControls("What controls are visible", false));
        assertTrue(AlphaNativeScreen.BrowserCommand.readsControls("What controls are available?", true));
        assertTrue(AlphaNativeScreen.BrowserCommand.readsControls("Which menu is open?", true));
        assertTrue(AlphaNativeScreen.BrowserCommand.readsControls("What menu is in front right now?", false));
        assertFalse(AlphaNativeScreen.BrowserCommand.readsControls("Which menu is open and press Library", true));
        assertTrue(AlphaNativeScreen.BrowserCommand.readsControls("Which fields are visible?", true));
        assertTrue(AlphaNativeScreen.BrowserCommand.readsControls("What fields can I edit on this screen?", true));
        assertTrue(AlphaNativeScreen.BrowserCommand.readsControls("List the visible fields", true));
        assertFalse(AlphaNativeScreen.BrowserCommand.readsControls("List the visible fields and press Send", true));
        assertFalse(AlphaNativeScreen.BrowserCommand.readsControls("List the visible fields in the document", false));
        assertTrue(AlphaNativeScreen.BrowserCommand.readsControls("What buttons are available on this screen?", true));
        assertTrue(AlphaNativeScreen.BrowserCommand.readsControls("Which panel is open and which fields are on it?", true));
        assertFalse(AlphaNativeScreen.BrowserCommand.readsControls("Which fields are visible? Press Send", false));
        assertFalse(AlphaNativeScreen.BrowserCommand.readsControls("What controls are on the Ask Alpha sheet?", false));
        assertTrue(AlphaNativeScreen.BrowserCommand.readsControls("Describe this screen", false));
        assertFalse(AlphaNativeScreen.BrowserCommand.readsControls("Describe this screen", true));
        assertTrue(AlphaNativeScreen.BrowserCommand.readsControls("What else is on this screen?", false));
        assertTrue(AlphaNativeScreen.BrowserCommand.readsControls("Scroll down — what else is on this screen?", false));
        assertFalse(AlphaNativeScreen.BrowserCommand.readsControls("Scroll down — what else is on this screen?", true));
        assertFalse(AlphaNativeScreen.BrowserCommand.readsControls("Scroll down then press Back", false));
        assertFalse(AlphaNativeScreen.BrowserCommand.readsControls("Read the address", false));
        var browser = new ComponentName("ai.alphacompute.native.browser", "ai.alphacompute.nativeapp.browser.BrowserActivity");
        String searchLabel = "Search Google or type a URL";
        var search = nativeAction("browser", "browser-home", "field", searchLabel);
        search.getExtras().putString("value", "unsubmitted query");
        assertNull(AlphaNativeScreen.Offer.parse(browser, List.of(search), 1));
        search.getExtras().remove("value");
        var home = AlphaNativeScreen.Offer.parse(browser, List.of(search,
            nativeAction("browser", "browser-home", "button", "Clear search")), 1);
        assertNotNull(home);
        JSONObject homeReport = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, home));
        assertFalse(homeReport.toString().contains("unsubmitted query"));
        assertTrue(home.summary().contains(searchLabel));
        assertNull(AlphaNativeScreen.Offer.parse(browser, List.of(
            nativeAction("browser", "browser-page", "field", searchLabel)), 1));
        var menu = nativeAction("browser", "browser-page", "button", "Menu");
        var page = AlphaNativeScreen.Offer.parse(browser, List.of(menu,
            nativeAction("browser", "browser-page", "button", "Edit address")), 1);
        assertNotNull(page);
        assertTrue(page.summary().contains("Edit address"));
        try (var host = Robolectric.buildActivity(Activity.class).setup()) {
            var task = new ComposingControls(host.get(), false, browser);
            NativeActions android = org.robolectric.shadow.api.Shadow.extract(getField(task.screen, "session"));
            var current = new AtomicBoolean(true);
            var descriptions = new ArrayList<AlphaNativeScreen.Description>();
            task.visit.describe(ScreenRead.CURRENT, current::get, descriptions::add);
            current.set(false);
            var replies = new ArrayList<String>();
            var press = AlphaNativeScreen.BrowserCommand.parse(AlphaOverlayChatClient.namedPhoneUse("Press New tab"));
            assertNotNull(press);
            task.visit.browserControl(press, () -> true, replies::add);
            assertTrue(replies.isEmpty());
            assertTrue(android.reads.get(0).signal().isCanceled());
            android.reads.get(0).reply().accept(List.of(menu));
            assertTrue(replies.isEmpty());
            var newTab = nativeAction("browser", "browser-menu", "button", "New tab");
            android.reads.get(1).reply().accept(List.of(newTab));
            assertEquals(java.util.Collections.singletonList(null), descriptions);
            assertEquals(List.of(newTab), android.presses);
            assertEquals(1, replies.size());
            var filling = new AtomicBoolean(true);
            var fill = AlphaNativeScreen.BrowserCommand.parse(AlphaOverlayChatClient.namedPhoneUse("Fill Address with draft.example"));
            assertNotNull(fill);
            task.visit.browserControl(fill, filling::get, replies::add);
            filling.set(false);
            task.visit.describe(ScreenRead.CURRENT, () -> true, descriptions::add);
            assertTrue(android.reads.get(2).signal().isCanceled());
            var field = nativeAction("browser", "browser-address", "field", "Address");
            android.reads.get(3).reply().accept(List.of(field));
            android.reads.get(2).reply().accept(List.of(field));
            assertEquals(2, descriptions.size());
            var latest = descriptions.get(1);
            assertTrue(latest.current().getAsBoolean());
            assertEquals("browser-address", latest.metadata().getJSONObject("screen").getString("layer"));
            assertEquals(List.of("Done."), replies);
            var recovery = new ArrayList<AlphaNativeScreen.Description>();
            int previousReads = android.reads.size();
            task.visit.describe(ScreenRead.CURRENT, () -> true, recovery::add);
            var expired = android.reads.get(previousReads);
            var main = shadowOf(Looper.getMainLooper());
            main.idleFor(java.time.Duration.ofMillis(4_999));
            assertTrue(recovery.isEmpty());
            assertFalse(expired.signal().isCanceled());
            main.idleFor(java.time.Duration.ofMillis(1));
            assertTrue(expired.signal().isCanceled());
            assertEquals(java.util.Collections.singletonList(null), recovery);
            assertEquals(previousReads + 1, android.reads.size());

            task.visit.describe(ScreenRead.CURRENT, () -> true, recovery::add);
            var fresh = android.reads.get(previousReads + 1);
            expired.reply().accept(List.of(newTab));
            assertEquals(java.util.Collections.singletonList(null), recovery);
            assertFalse(fresh.signal().isCanceled());
            fresh.reply().accept(List.of(field));
            assertEquals(2, recovery.size());
            assertTrue(recovery.get(1).current().getAsBoolean());
            assertEquals("browser-address", recovery.get(1).metadata().getJSONObject("screen").getString("layer"));
            assertEquals(List.of(newTab), android.presses);
            var address = AlphaNativeScreen.BrowserCommand.parse(AlphaOverlayChatClient.namedPhoneUse("Fill the Address field with orchard.invalid"));
            assertNotNull(address);
            task.visit.browserControl(address, () -> true, replies::add);
            android.reads.get(previousReads + 2).reply().accept(List.of(field));
            assertEquals(List.of(newTab, field), android.presses);
            assertEquals("orchard.invalid", android.lastValue);
            assertEquals(List.of("Done.", "Done."), replies);
            var typed = AlphaNativeScreen.BrowserCommand.parse(
                AlphaNativeScreen.BrowserCommand.localRequest("Could you please type orchid.invalid into the Address field?"));
            assertNotNull(typed);
            task.visit.browserControl(typed, () -> true, replies::add);
            android.reads.get(previousReads + 3).reply().accept(List.of(field));
            assertEquals(List.of(newTab, field, field), android.presses);
            assertEquals("orchid.invalid", android.lastValue);
            assertEquals(List.of("Done.", "Done.", "Done."), replies);
            task.overlay.chatClientForTest().close();
        }
        try (var host = Robolectric.buildActivity(Activity.class).setup()) {
            var browserApp = new ComponentName("ai.alphacompute.browser", AlphaSuitePolicy.SUITE_ACTIVITY);
            var task = new ComposingControls(host.get(), false, browserApp);
            NativeActions android = org.robolectric.shadow.api.Shadow.extract(getField(task.screen, "session"));
            var extras = new Bundle();
            extras.putString(SuiteScreenObservation.OFFER, """
                {"protocol":"ai.alphacompute.screen.v1","view":"browser","layer":"browser-find","revision":8,
                 "controls":[{"role":"field","label":"Find in page","id":"b54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                             {"role":"button","label":"Close find in page","id":"b54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
                """);
            var webFind = new DirectAction.Builder(SuiteScreenObservation.APP_ACTION).setExtras(extras).build();
            var results = new ArrayList<AlphaNativeScreen.Description>();
            var main = shadowOf(Looper.getMainLooper());
            task.visit.describe(ScreenRead.CURRENT, () -> true, results::add);
            main.idleFor(java.time.Duration.ofMillis(8_545));
            assertTrue(results.isEmpty());
            android.reads.get(0).reply().accept(List.of(webFind));
            assertEquals("browser-find", results.get(0).metadata().getJSONObject("screen").getString("layer"));
            assertTrue(results.get(0).current().getAsBoolean());
            task.visit.describe(ScreenRead.CURRENT, () -> true, results::add);
            assertFalse(results.get(0).current().getAsBoolean());
            main.idleFor(java.time.Duration.ofSeconds(9));
            assertTrue(android.reads.get(1).signal().isCanceled());
            assertNull(results.get(1));
            task.visit.describe(ScreenRead.CURRENT, () -> true, results::add);
            android.reads.get(1).reply().accept(List.of(webFind));
            assertEquals(2, results.size());
            task.screen.forgetForeground();
            android.reads.get(2).reply().accept(List.of(webFind));
            assertEquals(3, results.size());
            assertNull(results.get(2));
            assertTrue(android.presses.isEmpty());
            task.overlay.chatClientForTest().close();
        }
        var tab = nativeAction("browser", "browser-tabs", "button", "Open tab in position 8");
        var tabs = AlphaNativeScreen.Offer.parse(browser, List.of(tab,
            nativeAction("browser", "browser-tabs", "button", "Back to page")), 2);
        assertNotNull(tabs);
        var pick = AlphaNativeScreen.BrowserCommand.parse(AlphaOverlayChatClient.namedPhoneUse("Press Open tab in position 8"));
        assertNotNull(pick);
        assertTrue(pick.availableOn(tabs.layer()));
        assertFalse(pick.availableOn(page.layer()));
        tab.getExtras().putString("url", "https://example.test/private");
        assertNull(AlphaNativeScreen.Offer.parse(browser, List.of(tab), 3));
        assertNull(AlphaNativeScreen.Offer.parse(browser, List.of(nativeAction("browser", "browser-page", "button", "Open tab in position 1")), 3));
        assertNull(AlphaNativeScreen.Offer.parse(browser, List.of(nativeAction("browser", "browser-tabs", "field", "Open tab in position 1")), 3));
        for (String label : List.of("Open tab in position 0", "Open tab in position 9", "Open tab in position 02",
            "Open tab in position 2 Page", "Open tab by title", "Close tab")) {
            assertNull(AlphaNativeScreen.BrowserCommand.parse(AlphaOverlayChatClient.namedPhoneUse("Press " + label)));
            assertNull(AlphaNativeScreen.Offer.parse(browser, List.of(nativeAction("browser", "browser-tabs", "button", label)), 3));
        }
        assertTrue(AlphaNativeScreen.isOwnedScreenPackage(browser.getPackageName()));
        assertNull(AlphaNativeScreen.Offer.parse(new ComponentName(browser.getPackageName(), "OtherActivity"), List.of(menu), 1));

        var address = nativeAction("browser", "browser-address", "field", "Address");
        address.getExtras().putString("value", "https://example.test/private");
        assertNull(AlphaNativeScreen.Offer.parse(browser, List.of(address), 1));
        address.getExtras().remove("value");
        var editor = AlphaNativeScreen.Offer.parse(browser, List.of(address,
            nativeAction("browser", "browser-address", "button", "Cancel editing")), 2);
        assertNotNull(editor);
        JSONObject observation = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, editor));
        assertFalse(observation.toString().contains("example.test"));
        assertTrue(editor.summary().startsWith("Edit address\n\nVisible controls include "));
        assertEquals("Edit address is open in Browser. Button “Cancel editing”.",
            editor.summary(AlphaIpcContract.screenRead("List the enabled buttons"), "Browser"));
        assertFalse(editor.summary().contains("example.test"));
        assertNull(AlphaNativeScreen.Offer.parse(browser, List.of(address, menu), 2));
        assertNull(AlphaNativeScreen.Offer.parse(browser, List.of(address,
            nativeAction("browser", "browser-address", "button", "Go")), 2));

        var find = nativeAction("browser", "browser-find", "field", "Find in page");
        assertNotNull(AlphaNativeScreen.Offer.parse(browser, List.of(find,
            nativeAction("browser", "browser-find", "button", "Close find in page")), 3));
        assertNull(AlphaNativeScreen.Offer.parse(browser, List.of(find,
            nativeAction("browser", "browser-find", "button", "Next match")), 3));
        var close = nativeAction("browser", "browser-find", "button", "Close find in page");
        var previous = nativeAction("browser", "browser-find", "button", "Previous match");
        var next = nativeAction("browser", "browser-find", "button", "Next match");
        assertNull(AlphaNativeScreen.Offer.parse(browser, List.of(find, next, close), 3));
        var matches = AlphaNativeScreen.Offer.parse(browser, List.of(find, previous, next, close), 3);
        assertNotNull(matches);
        observation = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, matches));
        assertEquals(4, observation.getJSONObject("screen").getJSONArray("controls").length());
        next.getExtras().putString("query", "private");
        assertNull(AlphaNativeScreen.Offer.parse(browser, List.of(find, previous, next, close), 3));
    }

    // spec/app/calendar/editor.md, "Story: Write an event"; spec/app/calendar/index.md, "Picking a day in the week strip or the month dialog shows that day's timeline"; spec/app/calendar/index.md, "The owner reads again whenever a source can be read"
    @Test public void restrictsNativeCalendarToItsVisibleDraftAndNavigation() throws Exception {
        var calendar = new ComponentName("ai.alphacompute.native.calendar", "ai.alphacompute.nativeapp.calendar.CalendarActivity");
        var searchButton = nativeAction("calendar", "calendar-month", "button", "Search events");
        assertNotNull(AlphaNativeScreen.Offer.parse(calendar, List.of(searchButton), 1));
        var month = new ArrayList<DirectAction>();
        month.add(searchButton);
        for (int day = 1; day <= 31; day++) month.add(nativeAction("calendar", "calendar-month", "button", "Choose day " + day));
        var grid = AlphaNativeScreen.Offer.parse(calendar, month, 1);
        assertNotNull(grid);
        assertTrue(grid.summary().contains("Choose day 31"));
        for (String day : List.of("0", "01", "32", "1, has events")) {
            assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", "calendar-month", "button", "Choose day " + day)), 1));
        }
        assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", "calendar-day", "button", "Choose day 1")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", "calendar-month", "field", "Choose day 1")), 1));
        var reminder = AlphaNativeScreen.Offer.parse(calendar,
            List.of(nativeAction("calendar", "calendar-reminder", "button", "Back to calendar")), 1);
        assertNotNull(reminder);
        assertTrue(reminder.summary().contains("Reminder"));
        for (String label : List.of("Open reminder", "Complete", "Close event", "Back to calendar for Call")) {
            assertNull(AlphaNativeScreen.Offer.parse(calendar,
                List.of(nativeAction("calendar", "calendar-reminder", "button", label)), 1));
        }
        var first = nativeAction("calendar", "calendar-day", "button", "Choose date 2026-12-31");
        var second = nativeAction("calendar", "calendar-day", "button", "Choose date 2027-01-01");
        var retry = nativeAction("calendar", "calendar-day", "button", "Retry");
        assertNotNull(AlphaNativeScreen.Offer.parse(calendar, List.of(first, second, retry), 1));
        var week = AlphaNativeScreen.Offer.parse(calendar, List.of(first, second,
            nativeAction("calendar", "calendar-day", "button", "Previous week"),
            nativeAction("calendar", "calendar-day", "button", "Next week")), 1);
        assertNotNull(week);
        for (String label : List.of("Previous week", "Next week")) {
            assertTrue(week.summary().contains(label));
            assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", "calendar-day", "field", label)), 1));
            assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", "calendar-day", "button", label + ", has events")), 1));
            for (String layer : List.of("calendar-month", "calendar-agenda", "calendar-search", "calendar-new-event", "calendar-edit-event")) {
                assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", layer, "button", label)), 1));
            }
        }
        for (String hour : List.of("00:00", "09:00", "23:00")) {
            var time = "New event at " + hour;
            assertNotNull(AlphaNativeScreen.Offer.parse(calendar, List.of(first, nativeAction("calendar", "calendar-day", "button", time)), 1));
            assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", "calendar-new-event", "button", time)), 1));
        }
        for (String hour : List.of("24:00", "1:00", "13:01", "09:00 Meeting")) {
            assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", "calendar-day", "button", "New event at " + hour)), 1));
        }
        for (String layer : List.of("calendar-day", "calendar-agenda", "calendar-month", "calendar-search", "calendar-event-detail")) {
            assertNotNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", layer, "button", "Dismiss")), 1));
        }
        for (String date : List.of("2027-01-04", "2027-02-29", "2027-1-1", "0000-01-01", "2027-01-01, has events")) {
            assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(first,
                nativeAction("calendar", "calendar-day", "button", "Choose date " + date)), 1));
        }
        assertNotNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", "calendar-month", "button", "Refresh")), 1));
        for (String layer : List.of("calendar-month", "calendar-agenda", "calendar-search")) {
            assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", layer, "button", "Choose date 2027-01-01")), 1));
            assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", layer, "button", "Retry")), 1));
        }
        assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", "calendar-day", "button", "Refresh")), 1));
        var searchField = nativeAction("calendar", "calendar-search", "field", "Search events");
        assertNotNull(AlphaNativeScreen.Offer.parse(calendar, List.of(searchField), 2));
        assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(searchButton, searchField), 2));
        var dayRow = nativeAction("calendar", "calendar-day", "button", "Open event in position 1");
        var searchRow = nativeAction("calendar", "calendar-search", "button", "Open event in position 42");
        assertNotNull(AlphaNativeScreen.Offer.parse(calendar, List.of(dayRow, retry), 3));
        assertNotNull(AlphaNativeScreen.Offer.parse(calendar, List.of(
            nativeAction("calendar", "calendar-agenda", "button", "Open event in position 1"),
            nativeAction("calendar", "calendar-agenda", "button", "Day")), 3));
        assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", "calendar-day", "button", "Day")), 3));
        var results = AlphaNativeScreen.Offer.parse(calendar, List.of(searchField, searchRow), 3);
        assertNotNull(results);
        assertTrue(results.summary().contains("Open event in position 42"));
        assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(dayRow, searchRow), 3));
        assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(dayRow,
            nativeAction("calendar", "calendar-day", "button", "Open event in position 1")), 3));
        for (String layer : List.of("calendar-month", "calendar-event-detail", "calendar-new-event")) {
            assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(
                nativeAction("calendar", layer, "button", "Open event in position 1")), 3));
        }
        for (String invalid : List.of("0", "01", "1, Dentist", "1000000000")) {
            assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(
                nativeAction("calendar", "calendar-search", "button", "Open event in position " + invalid)), 3));
        }
        assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(
            nativeAction("calendar", "calendar-search", "field", "Open event in position 1")), 3));
        searchRow.getExtras().putString("eventId", "private-id");
        assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(searchField, searchRow), 3));

        var title = nativeAction("calendar", "calendar-new-event", "field", "Title");
        title.getExtras().putString("value", "private event title");
        assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(title), 1));
        title.getExtras().remove("value");
        var cancel = nativeAction("calendar", "calendar-new-event", "button", "Cancel");
        var draft = AlphaNativeScreen.Offer.parse(calendar, List.of(title, cancel), 3);
        assertNotNull(draft);
        JSONObject description = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, draft));
        var controls = description.getJSONObject("screen").getJSONArray("controls");
        assertEquals("destructive", controls.getJSONObject(0).getString("consequence"));
        assertEquals("destructive", controls.getJSONObject(1).getString("consequence"));
        assertFalse(description.toString().contains("private event title"));
        for (String layer : List.of("calendar-new-event", "calendar-edit-event")) {
            var start = nativeAction("calendar", layer, "button", "Choose date 2026-12-31");
            var end = nativeAction("calendar", layer, "button", "Choose date 2027-01-13");
            assertNotNull(AlphaNativeScreen.Offer.parse(calendar, List.of(end, start), 3));
            assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(start, nativeAction("calendar", layer, "button", "Choose date 2027-01-14")), 3));
            assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", layer, "button", "Dismiss")), 3));
        }
        var destination = nativeAction("calendar", "calendar-new-event", "button", "Select calendar in position 2");
        var choose = AlphaNativeScreen.Offer.parse(calendar, List.of(destination), 3);
        JSONObject destinationMetadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, choose));
        assertEquals("destructive", destinationMetadata.getJSONObject("screen").getJSONArray("controls").getJSONObject(0).getString("consequence"));
        assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", "calendar-edit-event", "button", "Select calendar in position 2")), 3));
        for (String suffix : List.of("0", "02", "Work", "2 personal")) {
            assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", "calendar-new-event", "button", "Select calendar in position " + suffix)), 3));
        }
        destination.getExtras().putString("account", "private");
        assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(destination), 3));
        for (String label : List.of("Earlier start", "Later start", "Shorter duration", "Longer duration", "All day")) {
            for (String layer : List.of("calendar-new-event", "calendar-edit-event")) {
                assertNotNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", layer, "button", label)), 3));
            }
            assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(nativeAction("calendar", "calendar-search", "button", label)), 3));
        }
        for (String label : List.of("Save", "Delete event", "Allow")) {
            assertNull(AlphaNativeScreen.Offer.parse(calendar, List.of(title, nativeAction("calendar", "calendar-new-event", "button", label)), 3));
        }
    }

    // spec/app/clock/index.md, "Story: Move between Clock tabs and sheets"; spec/app/clock/world.md, "Adding a city appends it once while under the limit"; spec/app/clock/timers.md, "Story: Run multiple countdown timers"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void keepsNativeClockTimerAndAlarmFieldsOnTheirOwnDrafts() throws Exception {
        var clock = new ComponentName("ai.alphacompute.native.clock", "ai.alphacompute.nativeapp.clock.ClockActivity");
        var search = nativeAction("clock", "clock-add-city", "field", "Search cities");
        String label = "Add city in result position 2";
        var city = nativeAction("clock", "clock-add-city", "button", label);
        var picker = AlphaNativeScreen.Offer.parse(clock, List.of(search, city), 1);
        assertNotNull(picker);
        assertTrue(picker.summary().contains(label));
        assertEquals("Add city is open in Clock. Field “Search cities”.",
            picker.summary(AlphaIpcContract.screenRead("Which panel is open and which fields are on it"), "Clock"));
        assertEquals("Add city is open in Clock. Field “Search cities”.",
            picker.summary(AlphaIpcContract.screenRead("What fields are visible here?"), "Clock"));
        for (String question : List.of("Which fields can I fill?", "List the editable fields", "What fields can you type in?")) {
            assertEquals("Add city is open in Clock. Field “Search cities”.", picker.summary(AlphaIpcContract.screenRead(question), "Clock"));
        }
        assertEquals(ScreenRead.NONE, AlphaIpcContract.screenRead("Which fields can I fill and press Add city?"));
        assertEquals(ScreenRead.NONE, AlphaIpcContract.screenRead("List the enabled fields and press Add city"));
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(city), 1));
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(nativeAction("clock", "clock-world", "button", label)), 1));
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(search, nativeAction("clock", "clock-add-city", "field", label)), 1));
        for (String position : List.of("0", "01", "1000", "2 London")) {
            assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(search,
                nativeAction("clock", "clock-add-city", "button", "Add city in result position " + position)), 1));
        }
        city.getExtras().putString("query", "London");
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(search, city), 1));
        var alarms = AlphaNativeScreen.Offer.parse(clock, List.of(
            nativeAction("clock", "clock-alarms", "button", "New alarm")), 1);
        assertNotNull(alarms);
        assertTrue(alarms.summary().contains("New alarm"));
        var single = nativeAction("clock", "clock-alarms", "button", "Edit alarm");
        var second = nativeAction("clock", "clock-alarms", "button", "Edit alarm in row 2");
        var last = nativeAction("clock", "clock-alarms", "button", "Edit alarm in row 64");
        var onlyAlarm = AlphaNativeScreen.Offer.parse(clock, List.of(single), 1);
        var rows = AlphaNativeScreen.Offer.parse(clock, List.of(second, last), 1);
        assertNotNull(onlyAlarm);
        assertNotNull(rows);
        var edit = new JSONObject().put("lease", "00000000-0000-4000-8000-000000000001")
            .put("role", "button").put("label", "Edit alarm");
        assertNotNull(onlyAlarm.measured(AlphaNativeScreen.Operation.parse(edit)));
        assertNull(rows.measured(AlphaNativeScreen.Operation.parse(edit)));
        assertNotNull(rows.measured(AlphaNativeScreen.Operation.parse(edit.put("label", "Edit alarm in row 2"))));
        assertNull(rows.measured(AlphaNativeScreen.Operation.parse(edit.put("role", "field").put("value", "name"))));
        JSONObject visible = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, rows));
        var row = visible.getJSONObject("screen").getJSONArray("controls").getJSONObject(1);
        assertEquals("Edit alarm in row 64", row.getString("label"));
        assertEquals("button", row.getString("role"));
        assertEquals(2, row.length());
        var rowOptions = AlphaNativeScreen.Offer.parse(clock, List.of(second, last,
            nativeAction("clock", "clock-alarms", "button", "Alarm options in row 2")), 1);
        var alarmMenu = AlphaNativeScreen.Offer.parse(clock, List.of(
            nativeAction("clock", "clock-alarm-options", "button", "Edit")), 2);
        assertEquals("Alarm options", AlphaNativeScreen.metadata(alarmMenu, null, null, 0L).getJSONObject("screen").getString("text"));
        var pressOptions = AlphaOverlayChatClient.namedPhoneUse("Press Alarm options in row 2");
        var pressEdit = AlphaOverlayChatClient.namedPhoneUse("Press Edit");
        var command = new JSONObject().put("lease", edit.getString("lease")).put("role", "button");
        assertNotNull(rowOptions.measured(AlphaNativeScreen.Operation.parse(command.put("label", pressOptions.label()))));
        assertNull(rowOptions.measured(AlphaNativeScreen.Operation.parse(command.put("label", "Alarm options in row 64"))));
        assertNotNull(alarmMenu.measured(AlphaNativeScreen.Operation.parse(command.put("label", pressEdit.label()))));
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(second,
            nativeAction("clock", "clock-alarm-options", "button", "Edit")), 2));
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(single, second), 1));
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(second, single), 1));
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(nativeAction("clock", "clock-world", "button", "Edit alarm")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(nativeAction("clock", "clock-alarms", "field", "Edit alarm in row 2")), 1));
        for (String invalid : List.of("Edit alarm in row 0", "Edit alarm in row 02", "Edit alarm in row 65", "Edit alarm at 09:15",
            "Pause timer in row 2", "Enable alarm", "Delete alarm", "Save")) {
            assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(nativeAction("clock", "clock-alarms", "button", invalid)), 1));
        }
        last.getExtras().putString("label", "Edit alarm in row 2");
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(second, last), 1));
        second.getExtras().putString("alarmId", "private");
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(second), 1));
        var running = AlphaNativeScreen.Offer.parse(clock, List.of(
            nativeAction("clock", "clock-stopwatch", "button", "Pause"),
            nativeAction("clock", "clock-stopwatch", "button", "Lap")), 2);
        assertNotNull(running);
        assertNotEquals(alarms.text(), running.text());
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(
            nativeAction("clock", "clock-stopwatch", "button", "Reset")), 2));

        var pause = nativeAction("clock", "clock-timer", "button", "Pause");
        var resume = nativeAction("clock", "clock-timer", "button", "Resume");
        var pauseSecond = nativeAction("clock", "clock-timer", "button", "Pause timer in row 2");
        var resumeLast = nativeAction("clock", "clock-timer", "button", "Resume timer in row 16");
        var timers = AlphaNativeScreen.Offer.parse(clock, List.of(pause, resume), 2);
        var timerRows = AlphaNativeScreen.Offer.parse(clock, List.of(
            nativeAction("clock", "clock-timer", "button", "New timer"), pauseSecond, resumeLast), 2);
        assertNotNull(timers);
        assertNotNull(timerRows);
        var transition = new JSONObject().put("lease", "00000000-0000-4000-8000-000000000001").put("role", "button");
        for (String action : List.of("Pause", "Resume")) {
            var request = AlphaNativeScreen.Operation.parse(transition.put("label", action));
            assertNotNull(timers.measured(request));
            assertNull(timerRows.measured(request));
        }
        JSONObject timerDrawing = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, timerRows));
        var timerControls = timerDrawing.getJSONObject("screen").getJSONArray("controls");
        for (int index : List.of(1, 2)) {
            var button = timerControls.getJSONObject(index);
            assertEquals(index == 1 ? "Pause timer in row 2" : "Resume timer in row 16", button.getString("label"));
            assertEquals("button", button.getString("role"));
            assertEquals(2, button.length());
            var request = AlphaNativeScreen.Operation.parse(transition.put("label", button.getString("label")));
            assertNotNull(timerRows.measured(request));
            assertNull(timers.measured(request));
        }
        assertNotNull(AlphaNativeScreen.Offer.parse(clock, List.of(pause, resumeLast), 2));
        assertNotNull(AlphaNativeScreen.Offer.parse(clock, List.of(pauseSecond, resume), 2));
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(pause, pauseSecond), 2));
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(resumeLast, resume), 2));
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(pauseSecond,
            nativeAction("clock", "clock-timer", "button", "Resume timer in row 2")), 2));
        for (String layer : List.of("clock-timers", "clock-alarms", "clock-new-timer", "clock-stopwatch", "clock-world")) {
            assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(nativeAction("clock", layer, "button", "Pause timer in row 2")), 2));
        }
        for (String invalid : List.of("Pause timer in row 0", "Resume timer in row 02", "Pause timer in row 17",
            "Resume timer in row 2 Lunch", "Pause Lunch", "Pause timer", "Edit alarm in row 2", "Start", "Reset", "Stop", "Delete timer")) {
            assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(nativeAction("clock", "clock-timer", "button", invalid)), 2));
        }
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(nativeAction("clock", "clock-timer", "field", "Pause")), 2));
        resumeLast.getExtras().putString("timerId", "private");
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(pauseSecond, resumeLast), 2));

        var timer = nativeAction("clock", "clock-new-timer", "field", "Timer label");
        var timerDraft = AlphaNativeScreen.Offer.parse(clock, List.of(timer,
            nativeAction("clock", "clock-new-timer", "button", "Increase Seconds")), 1);
        assertNotNull(timerDraft);
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(
            nativeAction("clock", "clock-timer", "field", "Timer label")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(timer,
            nativeAction("clock", "clock-new-timer", "button", "Start")), 1));

        var cancel = nativeAction("clock", "clock-new-alarm", "button", "Cancel");
        var alarmDraft = AlphaNativeScreen.Offer.parse(clock, List.of(cancel,
            nativeAction("clock", "clock-new-alarm", "field", "Alarm label"),
            nativeAction("clock", "clock-new-alarm", "button", "Weekdays"),
            nativeAction("clock", "clock-new-alarm", "button", "Vibrate"),
            nativeAction("clock", "clock-new-alarm", "button", "AM")), 2);
        assertNotNull(alarmDraft);
        JSONObject metadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, alarmDraft));
        var controls = metadata.getJSONObject("screen").getJSONArray("controls");
        assertEquals("destructive", controls.getJSONObject(0).getString("consequence"));
        assertEquals("destructive", controls.getJSONObject(1).getString("consequence"));
        for (String layer : List.of("clock-new-alarm", "clock-edit-alarm")) {
            var mounted = new ArrayList<DirectAction>();
            mounted.add(nativeAction("clock", layer, "field", "Alarm label"));
            for (String alarmControl : List.of("Cancel", "Increase hour", "Decrease hour", "Increase minute", "Decrease minute",
                "PM", "Vibrate", "Snooze duration", "Mute alarm sound", "Weekdays", "Weekends", "Every day", "One-time", "Repeat on Monday", "Repeat on Tuesday",
                "Repeat on Wednesday", "Repeat on Thursday", "Repeat on Friday", "Repeat on Saturday", "Repeat on Sunday")) {
                mounted.add(nativeAction("clock", layer, "button", alarmControl));
            }
            var fullDraft = AlphaNativeScreen.Offer.parse(clock, mounted, 3);
            assertNotNull(fullDraft);
            assertTrue(fullDraft.summary().contains("Repeat on Sunday"));
            var monday = nativeAction("clock", layer, "toggle-on", "Repeat on Monday");
            var sunday = nativeAction("clock", layer, "toggle-off", "Repeat on Sunday");
            var vibrate = nativeAction("clock", layer, "toggle-off", "Vibrate");
            var repeat = AlphaNativeScreen.Offer.parse(clock, List.of(monday, sunday, vibrate), 4);
            assertNotNull(repeat);
            assertTrue(repeat.summary().contains("Repeat on Monday (on)"));
            assertTrue(repeat.summary().contains("Repeat on Sunday (off)"));
            assertTrue(repeat.summary().contains("Vibrate (off)"));
            JSONObject drawing = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, repeat));
            var toggle = drawing.getJSONObject("screen").getJSONArray("controls").getJSONObject(0);
            assertEquals("toggle", toggle.getString("role"));
            assertEquals("on", toggle.getString("value"));
            var press = new JSONObject().put("lease", "00000000-0000-4000-8000-000000000001")
                .put("role", "button").put("label", "Repeat on Monday");
            assertNotNull(repeat.measured(AlphaNativeScreen.Operation.parse(press)));
            assertNull(repeat.measured(AlphaNativeScreen.Operation.parse(press.put("role", "field").put("value", "off"))));
            var duplicate = nativeAction("clock", layer, "button", "Repeat on Tuesday");
            duplicate.getExtras().putString("label", "Repeat on Monday");
            assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(monday, duplicate), 4));
            for (String invalid : List.of("Cancel", "Repeat on Holiday", "Weekdays")) {
                assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(nativeAction("clock", layer, "toggle-on", invalid)), 4));
            }
            monday.getExtras().putInt("mask", 127);
            assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(monday), 4));
            assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(mounted.get(6),
                nativeAction("clock", layer, "button", "AM")), 4));
        }
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(nativeAction("clock", "clock-alarms", "button", "Repeat on Monday")), 4));
        var close = nativeAction("clock", "clock-snooze", "button", "Close snooze duration");
        var selected = nativeAction("clock", "clock-snooze", "selected", "10m");
        var fifteen = nativeAction("clock", "clock-snooze", "button", "15m");
        var snoozePicker = AlphaNativeScreen.Offer.parse(clock, List.of(close, selected, fifteen), 5);
        assertNotNull(snoozePicker);
        assertEquals("Snooze duration", snoozePicker.text());
        assertTrue(snoozePicker.summary().contains("10m (selected)"));
        assertTrue(snoozePicker.summary().contains("15m"));
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(fifteen), 5));
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(close, selected,
            nativeAction("clock", "clock-snooze", "selected", "15m")), 5));
        for (String invalid : List.of("12m", "Vibrate", "Alarm label", "Snooze", "Save alarm")) {
            assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(close,
                nativeAction("clock", "clock-snooze", "button", invalid)), 5));
        }
        assertNull(AlphaNativeScreen.Offer.parse(clock, List.of(cancel, fifteen), 5));
    }

    // spec/app/contacts/index.md, "Story: Add or change a contact"; spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo"
    @Test public void keepsNativeContactAndReminderDraftActionsOnTheirMountedLayers() throws Exception {
        var contacts = new ComponentName("ai.alphacompute.native.contacts", "ai.alphacompute.nativeapp.contacts.ContactsActivity");
        var row = nativeAction("contacts", "contacts-list", "button", "Open contact in position 3");
        assertNotNull(AlphaNativeScreen.Offer.parse(contacts, List.of(row), 1));
        assertNotNull(AlphaNativeScreen.Offer.parse(contacts, List.of(nativeAction("contacts", "contacts-list", "button", "Open contact in position 61")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(contacts, List.of(nativeAction("contacts", "contacts-list", "button", "Open contact in position 1000000000")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(contacts, List.of(nativeAction("contacts", "contacts-detail", "button", "Open contact in position 3")), 1));
        String contactDraft = "contacts-new";
        var cancelContact = nativeAction("contacts", contactDraft, "button", "Cancel");
        var phoneField = nativeAction("contacts", contactDraft, "field", "Second phone (optional)");
        phoneField.getExtras().putString("value", "private phone value");
        assertNull(AlphaNativeScreen.Offer.parse(contacts, List.of(phoneField), 1));
        phoneField.getExtras().remove("value");
        var draft = AlphaNativeScreen.Offer.parse(contacts, List.of(cancelContact, phoneField), 2);
        assertNotNull(draft);
        assertEquals("New contact", draft.text());
        JSONObject metadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, draft));
        assertEquals("destructive", metadata.getJSONObject("screen").getJSONArray("controls").getJSONObject(0).getString("consequence"));
        assertFalse(metadata.toString().contains("private phone value"));
        assertNull(AlphaNativeScreen.Offer.parse(contacts, List.of(phoneField, nativeAction("contacts", contactDraft, "button", "Save")), 2));
        var mobile = nativeAction("contacts", contactDraft, "selected", "Phone Mobile");
        var work = nativeAction("contacts", contactDraft, "button", "Phone Work");
        var kinds = AlphaNativeScreen.Offer.parse(contacts, List.of(mobile, work,
            nativeAction("contacts", contactDraft, "selected", "Email Work")), 3);
        assertNotNull(kinds);
        assertTrue(kinds.summary().contains("Phone Mobile (selected), Phone Work, Email Work (selected)"));
        assertNull(AlphaNativeScreen.Offer.parse(contacts, List.of(mobile,
            nativeAction("contacts", contactDraft, "selected", "Phone Work")), 4));
        assertNull(AlphaNativeScreen.Offer.parse(contacts, List.of(nativeAction("contacts", "contacts-edit", "button", "Phone Work")), 4));

        var reminders = new ComponentName("ai.alphacompute.native.reminders", "ai.alphacompute.nativeapp.reminders.RemindersActivity");
        var overview = nativeAction("reminders", "reminders-overview", "field", "Search reminders");
        assertNotNull(AlphaNativeScreen.Offer.parse(reminders, List.of(overview,
            nativeAction("reminders", "reminders-overview", "button", "New list")), 1));
        var listName = nativeAction("reminders", "reminders-new-list", "field", "List name");
        var newList = AlphaNativeScreen.Offer.parse(reminders, List.of(listName,
            nativeAction("reminders", "reminders-new-list", "button", "Close list editor")), 2);
        assertNotNull(newList);
        JSONObject listMetadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, newList));
        var listControls = listMetadata.getJSONObject("screen").getJSONArray("controls");
        assertEquals("destructive", listControls.getJSONObject(0).getString("consequence"));
        assertEquals("destructive", listControls.getJSONObject(1).getString("consequence"));
        assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(listName, overview), 3));
        assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(listName,
            nativeAction("reminders", "reminders-new-list", "button", "Save")), 3));
        assertNotNull(AlphaNativeScreen.Offer.parse(reminders, List.of(overview), 1));
        assertNotNull(AlphaNativeScreen.Offer.parse(reminders, List.of(overview,
            nativeAction("reminders", "reminders-overview", "button", "Clear")), 1));
        var customList = nativeAction("reminders", "reminders-overview", "button", "Open list in position 82");
        var customLists = AlphaNativeScreen.Offer.parse(reminders, List.of(overview, customList), 2);
        assertNotNull(customLists);
        assertTrue(customLists.summary().contains("Open list in position 82"));
        assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(customList), 2));
        assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(overview, customList,
            nativeAction("reminders", "reminders-overview", "button", "Clear")), 2));
        for (String suffix : List.of("0", "02", "2 Private", "1000000000")) {
            assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(overview,
                nativeAction("reminders", "reminders-overview", "button", "Open list in position " + suffix)), 2));
        }
        customList.getExtras().putString("name", "private");
        assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(overview, customList), 2));
        for (String layer : List.of("reminders-search", "reminders-list")) {
            var anchor = layer.equals("reminders-search") ? nativeAction("reminders", layer, "field", "Search reminders")
                : nativeAction("reminders", layer, "button", "Back");
            assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(anchor,
                nativeAction("reminders", layer, "button", "Open list in position 82")), 2));
            var reminderRow = nativeAction("reminders", layer, "button", "Open reminder in position 82");
            var rows = AlphaNativeScreen.Offer.parse(reminders, List.of(anchor, reminderRow), 2);
            assertNotNull(rows);
            assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(reminderRow), 2));
            for (String suffix : List.of("0", "02", "2 Private", "1000000000")) {
                assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(anchor,
                    nativeAction("reminders", layer, "button", "Open reminder in position " + suffix)), 2));
            }
            reminderRow.getExtras().putString("title", "private");
            assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(anchor, reminderRow), 2));
        }
        assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(overview,
            nativeAction("reminders", "reminders-overview", "button", "Open reminder in position 1")), 2));
        var quick = nativeAction("reminders", "reminders-list", "field", "New reminder...");
        assertNotNull(AlphaNativeScreen.Offer.parse(reminders, List.of(quick), 2));
        assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(quick,
            nativeAction("reminders", "reminders-list", "button", "Add")), 2));
        String filters = "reminders-filters";
        var due = nativeAction("reminders", filters, "selected", "Due date");
        var allPriorities = nativeAction("reminders", filters, "selected", "All priorities");
        var show = nativeAction("reminders", filters, "button", "Show completed");
        var hide = nativeAction("reminders", filters, "button", "Hide completed");
        var menu = AlphaNativeScreen.Offer.parse(reminders, List.of(due, show, allPriorities,
            nativeAction("reminders", filters, "button", "High priority")), 3);
        assertTrue(menu.summary().contains("Due date (selected)"));
        assertTrue(menu.summary().contains("All priorities (selected)"));
        JSONObject menuInfo = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, menu));
        var choices = menuInfo.getJSONObject("screen").getJSONArray("controls");
        assertEquals("selected", choices.getJSONObject(0).getString("value"));
        assertEquals("button", choices.getJSONObject(1).getString("role"));
        assertEquals("option", choices.getJSONObject(3).getString("role"));
        assertNotNull(AlphaNativeScreen.Offer.parse(reminders, List.of(hide), 4));
        for (var invalid : List.of(hide, nativeAction("reminders", filters, "selected", "Title"),
            nativeAction("reminders", filters, "selected", "Low priority"),
            nativeAction("reminders", filters, "button", "Clear completed"),
            nativeAction("reminders", filters, "selected", "Hide completed"))) {
            assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(due, allPriorities, show, invalid), 4));
        }
        assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(nativeAction("reminders", "reminders-list", "button", "Show completed")), 4));
        for (String label : List.of("Date", "Time", "Today", "Tomorrow", "Next week", "9:00 AM", "12:00 PM", "3:00 PM", "6:00 PM")) {
            for (String layer : List.of("reminders-editor", "reminders-edit-editor")) {
                assertNotNull(AlphaNativeScreen.Offer.parse(reminders, List.of(nativeAction("reminders", layer, "button", label)), 3));
            }
            assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(nativeAction("reminders", "reminders-editor-alert", "button", label)), 3));
        }
        for (var choice : Map.of("reminders-editor-priority", "High", "reminders-editor-repeat", "Every 3 months",
            "reminders-editor-alert", "15 minutes before").entrySet()) {
            var page = AlphaNativeScreen.Offer.parse(reminders, List.of(
                nativeAction("reminders", choice.getKey(), "button", "Back"),
                nativeAction("reminders", choice.getKey(), "button", choice.getValue())), 3);
            assertNotNull(page);
            JSONObject shown = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, page));
            assertFalse(shown.getJSONObject("screen").getJSONArray("controls").getJSONObject(1).has("consequence"));
            assertNull(AlphaNativeScreen.Offer.parse(reminders,
                List.of(nativeAction("reminders", "reminders-editor-list", "button", choice.getValue())), 3));
        }
        String picker = "reminders-editor-list";
        var pickerBack = nativeAction("reminders", picker, "button", "Back");
        var listChoice = nativeAction("reminders", picker, "button", "Select list in position 2");
        var destinations = AlphaNativeScreen.Offer.parse(reminders, List.of(pickerBack, listChoice), 4);
        assertNotNull(destinations);
        JSONObject pickerContext = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, destinations));
        var pickerControls = pickerContext.getJSONObject("screen").getJSONArray("controls");
        assertFalse(pickerControls.getJSONObject(0).has("consequence"));
        assertEquals("destructive", pickerControls.getJSONObject(1).getString("consequence"));
        var standalone = new ComponentName("ai.alphacompute.reminders", AlphaSuitePolicy.SUITE_ACTIVITY);
        var pickerExtras = new Bundle();
        pickerExtras.putString(SuiteScreenObservation.OFFER, """
            {"protocol":"ai.alphacompute.screen.v1","view":"reminders","layer":"reminders-task-list","revision":7,"controls":[
              {"role":"button","label":"Back","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"},
              {"role":"button","label":"Select list in position 2","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """);
        var pickerAction = new DirectAction.Builder(SuiteScreenObservation.APP_ACTION).setExtras(pickerExtras).build();
        var standaloneChoice = AlphaNativeScreen.Offer.parse(standalone, List.of(pickerAction), 4);
        assertNotNull(standaloneChoice);
        var listScreen = AlphaNativeScreen.metadata(standaloneChoice, null, null, 0L).getJSONObject("screen");
        assertEquals("List", listScreen.getString("text"));
        var secondList = listScreen.getJSONArray("controls").getJSONObject(1);
        assertEquals("destructive", secondList.getString("consequence"));
        assertFalse(secondList.has("value"));
        assertFalse(secondList.has("id"));
        var selectList = AlphaNativeScreen.Operation.parse(new JSONObject().put("lease", "00000000-0000-4000-8000-000000000001")
            .put("role", "button").put("label", "Select list in position 2"));
        assertNotNull(standaloneChoice.measured(selectList));
        assertEquals("Reminders\n\nSelect list in position 2 for this draft. The reminder stays unsaved.",
            selectList.draftReviewDetail(standaloneChoice.view(), standaloneChoice.layer()));
        assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(listChoice), 4));
        for (String invalid : List.of("Private list", "Select list in position 01", "Select list in position 0", "Select list in position 1234567890", "Save")) {
            assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(pickerBack, nativeAction("reminders", picker, "button", invalid)), 4));
        }
        assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(pickerBack,
            nativeAction("reminders", picker, "field", "Select list in position 2")), 4));
        listChoice.getExtras().putString("name", "Private list");
        assertNull(AlphaNativeScreen.Offer.parse(reminders, List.of(pickerBack, listChoice), 4));
        for (String layer : List.of("reminders-list", "reminders-editor", "reminders-editor-alert")) {
            var back = AlphaNativeScreen.Offer.parse(reminders, List.of(nativeAction("reminders", layer, "button", "Back")), 3);
            assertNotNull(back);
            JSONObject described = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, back));
            assertEquals(!layer.equals("reminders-editor-alert"),
                described.getJSONObject("screen").getJSONArray("controls").getJSONObject(0).has("consequence"));
        }
    }

    // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
    @Test public void readsSignedTelegramDraftsWithoutOfferingTheSendOrResolveButtons() throws Exception {
        var telegram = new ComponentName("ai.alphacompute.native.telegram", "ai.alphacompute.nativeapp.telegram.TelegramActivity");
        var username = nativeAction("telegram", "telegram-new-chat", "field", "Username (e.g. @alex)");
        assertNotNull(AlphaNativeScreen.Offer.parse(telegram, List.of(username), 1));
        assertNull(AlphaNativeScreen.Offer.parse(telegram, List.of(username,
            nativeAction("telegram", "telegram-new-chat", "button", "Open")), 1));
        String layer = "telegram-conversation";
        var draft = nativeAction("telegram", layer, "field", "Message");
        draft.getExtras().putString("value", "private draft");
        assertNull(AlphaNativeScreen.Offer.parse(telegram, List.of(draft), 1));
        draft.getExtras().remove("value");
        var search = nativeAction("telegram", layer, "field", "Search messages in chat");
        var clear = nativeAction("telegram", layer, "button", "Clear search");
        assertNotNull(AlphaNativeScreen.Offer.parse(telegram, List.of(draft, search), 2));
        var conversation = AlphaNativeScreen.Offer.parse(telegram, List.of(draft, search, clear), 2);
        assertNotNull(conversation);
        JSONObject observation = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, conversation));
        var controls = observation.getJSONObject("screen").getJSONArray("controls");
        assertFalse(observation.toString().contains("private draft"));
        assertEquals("destructive", controls.getJSONObject(0).getString("consequence"));
        assertFalse(controls.getJSONObject(1).has("consequence"));
        assertFalse(controls.getJSONObject(2).has("consequence"));
        assertNull(AlphaNativeScreen.Offer.parse(telegram, List.of(draft, clear), 2));
        var listSearch = nativeAction("telegram", "telegram-chats", "field", "Search Telegram");
        var listClear = nativeAction("telegram", "telegram-chats", "button", "Clear search");
        assertNotNull(AlphaNativeScreen.Offer.parse(telegram, List.of(listSearch, listClear), 3));
        var saved = nativeAction("telegram", "telegram-chats", "button", "Saved Messages");
        assertNotNull(AlphaNativeScreen.Offer.parse(telegram, List.of(listSearch, saved), 3));
        assertNull(AlphaNativeScreen.Offer.parse(telegram, List.of(
            nativeAction("telegram", "telegram-chats", "button", "Private peer")), 3));
        assertNull(AlphaNativeScreen.Offer.parse(telegram, List.of(listClear), 3));
        assertNull(AlphaNativeScreen.Offer.parse(telegram, List.of(listSearch, clear), 3));
        clear.getExtras().putString("value", "private query");
        assertNull(AlphaNativeScreen.Offer.parse(telegram, List.of(search, clear), 3));
        assertNull(AlphaNativeScreen.Offer.parse(telegram, List.of(draft,
            nativeAction("telegram", layer, "button", "Send")), 2));
    }

    // spec/app/maps/index.md, "Story: Move between the screen's modes"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void readsMountedMapResultsByPositionWithoutAcceptingAnAddressOrStartingNavigation() throws Exception {
        var maps = new ComponentName("ai.alphacompute.native.maps", "ai.alphacompute.nativeapp.maps.MapsActivity");
        var search = nativeAction("maps", "maps-results", "field", "Search");
        var result = nativeAction("maps", "maps-results", "button", "Open result in position 61");
        assertNotNull(AlphaNativeScreen.Offer.parse(maps, List.of(search, result), 1));
        result.getExtras().putString("address", "private address");
        assertNull(AlphaNativeScreen.Offer.parse(maps, List.of(search, result), 1));
        for (String label : List.of("Open result in position 0", "Open result in position 1000000000", "Start navigation")) {
            assertNull(AlphaNativeScreen.Offer.parse(maps, List.of(search, nativeAction("maps", "maps-results", "button", label)), 2));
        }
        assertNull(AlphaNativeScreen.Offer.parse(maps, List.of(nativeAction("maps", "maps-main", "button", "Open result in position 61")), 3));
        assertNotNull(AlphaNativeScreen.Offer.parse(maps, List.of(nativeAction("maps", "maps-place-detail", "button", "Close place detail")), 4));
        var rename = nativeAction("maps", "maps-place-detail", "button", "Rename");
        var card = AlphaNativeScreen.Offer.parse(maps, List.of(rename), 4);
        assertNotNull(card);
        JSONObject metadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, card));
        assertFalse(metadata.getJSONObject("screen").getJSONArray("controls").getJSONObject(0).has("consequence"));
        assertNull(AlphaNativeScreen.Offer.parse(maps, List.of(nativeAction("maps", "maps-results", "button", "Rename")), 4));

        String layer = "maps-place-name";
        var field = nativeAction("maps", layer, "field", "Place name");
        var cancel = nativeAction("maps", layer, "button", "Cancel");
        var dialog = AlphaNativeScreen.Offer.parse(maps, List.of(field, cancel), 5);
        assertEquals("Rename place\n\nVisible controls include Place name, Cancel.", dialog.summary());
        metadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, dialog));
        var controls = metadata.getJSONObject("screen").getJSONArray("controls");
        for (int i = 0; i < controls.length(); i++) {
            assertEquals("destructive", controls.getJSONObject(i).getString("consequence"));
            assertFalse(controls.getJSONObject(i).has("value"));
        }
        var input = new JSONObject().put("lease", "00000000-0000-4000-8000-000000000001").put("role", "field").put("label", "Place name");
        String name = " " + "a".repeat(298) + " ";
        var fill = AlphaNativeScreen.Operation.parse(input.put("value", name));
        assertNotNull(dialog.measured(fill));
        assertTrue(fill.draftReviewDetail("maps", layer).contains(name));
        for (String invalid : List.of("", "   ", "\u00a0", "one\ntwo", "one\ttwo", "a".repeat(301))) {
            assertNull(dialog.measured(AlphaNativeScreen.Operation.parse(input.put("value", invalid))));
        }
        input.remove("value");
        var discard = AlphaNativeScreen.Operation.parse(input.put("role", "button").put("label", "Cancel"));
        assertNotNull(dialog.measured(discard));
        assertTrue(discard.draftReviewDetail("maps", layer).contains("discards the unsaved name"));
        assertNull(AlphaNativeScreen.Offer.parse(maps, List.of(field, cancel, rename), 5));
        for (String label : List.of("Apply", "Rename", "Close place detail")) {
            assertNull(AlphaNativeScreen.Offer.parse(maps, List.of(field, cancel, nativeAction("maps", layer, "button", label)), 5));
        }
        field.getExtras().putString("value", "private place");
        assertNull(AlphaNativeScreen.Offer.parse(maps, List.of(field, cancel), 5));
    }

    @Test public void keepsNativePreviewCommandsBoundToTheirModeAndOwnerReview() throws Exception {
        var camera = new ComponentName("ai.alphacompute.native.camera", "ai.alphacompute.nativeapp.camera.CameraActivity");
        var light = nativeAction("camera", "camera-video", "button", "Light on");
        var lightOff = nativeAction("camera", "camera-video", "selected", "Light off");
        var zoom = nativeAction("camera", "camera-video", "button", "2x");
        var live = AlphaNativeScreen.Offer.parse(camera, List.of(light, lightOff, zoom), 1);
        assertNotNull(live);
        JSONObject metadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, live));
        var controls = metadata.getJSONObject("screen").getJSONArray("controls");
        assertEquals("outward", controls.getJSONObject(0).getString("consequence"));
        assertEquals("selected", controls.getJSONObject(1).getString("value"));
        assertFalse(controls.getJSONObject(2).has("consequence"));
        assertNull(AlphaNativeScreen.Offer.parse(camera, List.of(light, zoom), 1));
        assertNull(AlphaNativeScreen.Offer.parse(camera, List.of(nativeAction("camera", "camera-photo", "button", "Light on")), 2));
        assertNull(AlphaNativeScreen.Offer.parse(camera, List.of(light, lightOff, nativeAction("camera", "camera-video", "button", "Start recording")), 3));
        for (String layer : List.of("camera-photo", "camera-video")) {
            for (String state : List.of("Off", "3s", "10s")) {
                var timer = nativeAction("camera", layer, "button", "Timer: " + state);
                assertNotNull(AlphaNativeScreen.Offer.parse(camera, List.of(timer), 3));
                assertNull(AlphaNativeScreen.Offer.parse(camera, List.of(timer, nativeAction("camera", layer, "button", "Timer: Off")), 3));
            }
            assertNull(AlphaNativeScreen.Offer.parse(camera, List.of(nativeAction("camera", layer, "button", "Timer: 4s")), 3));
        }
        var files = new ComponentName("ai.alphacompute.native.files", "ai.alphacompute.nativeapp.files.FilesActivity");
        assertNotNull(AlphaNativeScreen.Offer.parse(files, List.of(nativeAction("files", "files-filter", "field", "Search files")), 4));
        var rename = nativeAction("files", "files-preview-actions", "button", "Rename");
        var menu = AlphaNativeScreen.Offer.parse(files, List.of(rename), 5);
        assertNotNull(menu);
        metadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, menu));
        assertEquals("destructive", metadata.getJSONObject("screen").getJSONArray("controls").getJSONObject(0).getString("consequence"));
        assertNull(AlphaNativeScreen.Offer.parse(files, List.of(rename, nativeAction("files", "files-preview-actions", "button", "Share")), 6));
        assertNull(AlphaNativeScreen.Offer.parse(files, List.of(nativeAction("files", "files-delete", "button", "Delete")), 7));
        for (String layer : List.of("files-library", "files-filter")) {
            var row = nativeAction("files", layer, "button", "Open folder in position 61");
            var storage = nativeAction("files", layer, "button", "Internal storage");
            var crumb = nativeAction("files", layer, "button", "Open breadcrumb in position 2");
            assertNotNull(AlphaNativeScreen.Offer.parse(files, List.of(row, storage, crumb), 8));
            for (String type : List.of("PDF", "image", "text")) {
                String prefix = "Open " + type + " in position ";
                var file = nativeAction("files", layer, "button", prefix + "2");
                var listing = AlphaNativeScreen.Offer.parse(files, List.of(row, storage, crumb, file), 8);
                assertNotNull(listing);
                var request = new JSONObject().put("lease", "2a2892d9-1cd3-4d88-a01a-d26744f13616")
                    .put("role", "button").put("label", prefix + "2");
                assertNotNull(listing.measured(AlphaNativeScreen.Operation.parse(request)));
                assertNull(AlphaNativeScreen.Offer.parse(files, List.of(row, nativeAction("files", layer, "button", prefix + "61")), 8));
                assertNull(AlphaNativeScreen.Offer.parse(files, List.of(nativeAction("files", layer, "field", prefix + "2")), 8));
                assertNull(AlphaNativeScreen.Offer.parse(files, List.of(nativeAction("files", "files-home", "button", prefix + "2")), 8));
                file.getExtras().putString("name", "private");
                assertNull(AlphaNativeScreen.Offer.parse(files, List.of(file), 8));
            }
            for (String invalid : List.of("Open text in position 01", "Open text in position 1 private", "Open PDF in position 0", "Open image in position 02",
                "Open PDF in position 1000000000", "Open image in position 2 private")) {
                assertNull(AlphaNativeScreen.Offer.parse(files, List.of(nativeAction("files", layer, "button", invalid)), 8));
            }
            crumb.getExtras().putString("path", "private");
            assertNull(AlphaNativeScreen.Offer.parse(files, List.of(crumb), 8));
            assertNull(AlphaNativeScreen.Offer.parse(files, List.of(
                nativeAction("files", layer, "button", "Open breadcrumb in position 1")), 8));
            row.getExtras().putString("path", "private");
            assertNull(AlphaNativeScreen.Offer.parse(files, List.of(row), 8));
            for (String invalid : List.of("0", "01", "1000000000", "private")) {
                assertNull(AlphaNativeScreen.Offer.parse(files, List.of(
                    nativeAction("files", layer, "button", "Open folder in position " + invalid)), 8));
                assertNull(AlphaNativeScreen.Offer.parse(files, List.of(
                    nativeAction("files", layer, "button", "Open breadcrumb in position " + invalid)), 8));
            }
        }
        assertNull(AlphaNativeScreen.Offer.parse(files, List.of(
            nativeAction("files", "files-home", "button", "Open breadcrumb in position 2")), 8));
        for (String draft : List.of("files-folder-draft", "files-rename-draft")) {
            boolean renameDraft = draft.equals("files-rename-draft");
            String name = renameDraft ? "Name" : "Folder name";
            var field = nativeAction("files", draft, "field", name);
            var cancel = nativeAction("files", draft, "button", "Cancel");
            var dialog = AlphaNativeScreen.Offer.parse(files, List.of(field, cancel), 9);
            assertNotNull(dialog);
            assertEquals((renameDraft ? "Rename" : "New folder") + "\n\nVisible controls include " + name + ", Cancel.", dialog.summary());
            metadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, dialog));
            controls = metadata.getJSONObject("screen").getJSONArray("controls");
            assertEquals(2, controls.length());
            for (int index = 0; index < controls.length(); index++) {
                assertEquals("destructive", controls.getJSONObject(index).getString("consequence"));
                assertFalse(controls.getJSONObject(index).has("value"));
            }
            var input = new JSONObject().put("lease", "00000000-0000-4000-8000-000000000001")
                .put("role", "field").put("label", name);
            var fill = AlphaNativeScreen.Operation.parse(input.put("value", "Projects"));
            assertNotNull(dialog.measured(fill));
            assertTrue(fill.draftReviewDetail("files", draft).contains("Projects"));
            assertTrue(fill.draftReviewDetail("files", draft).contains("draft only"));
            assertNotNull(dialog.measured(AlphaNativeScreen.Operation.parse(input.put("value", ""))));
            assertNull(AlphaNativeScreen.Offer.parse(files, List.of(nativeAction("files", draft, "field", renameDraft ? "Folder name" : "Name")), 9));
            assertNull(AlphaNativeScreen.Offer.parse(files, List.of(nativeAction("files", draft, "button", name)), 9));
            for (String invalid : List.of("one/two", "..", "   ", "one\ntwo", "a".repeat(256))) {
                assertNull(dialog.measured(AlphaNativeScreen.Operation.parse(input.put("value", invalid))));
            }
            assertNull(AlphaNativeScreen.Offer.parse(files, List.of(field, cancel, nativeAction("files", draft, "button", renameDraft ? "Rename" : "Create")), 9));
            for (String extra : List.of("value", "path")) {
                field.getExtras().putString(extra, "private");
                assertNull(AlphaNativeScreen.Offer.parse(files, List.of(field, cancel), 9));
                field.getExtras().remove(extra);
            }
        }
    }

    @Test public void describesOnlyThePublicWalletSectionsAndTheVisibleReceiveOpener() throws Exception {
        var wallet = new ComponentName("ai.alphacompute.native.wallet", "ai.alphacompute.nativeapp.wallet.WalletActivity");
        var crypto = nativeAction("wallet", "wallet-sections", "button", "Crypto");
        var passes = nativeAction("wallet", "wallet-sections", "button", "Passes & Cards");
        var receive = nativeAction("wallet", "wallet-sections", "button", "Receive");
        var offer = AlphaNativeScreen.Offer.parse(wallet, List.of(passes, receive), 1);
        assertNotNull(offer);
        JSONObject metadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, offer));
        var controls = metadata.getJSONObject("screen").getJSONArray("controls");
        assertEquals("tab", controls.getJSONObject(0).getString("role"));
        assertEquals("Crypto", controls.getJSONObject(0).getString("label"));
        assertEquals("selected", controls.getJSONObject(0).getString("value"));
        assertFalse(controls.getJSONObject(1).has("value"));
        assertNotNull(AlphaNativeScreen.Offer.parse(wallet, List.of(crypto), 2));
        assertNull(AlphaNativeScreen.Offer.parse(wallet, List.of(crypto, passes), 2));
        assertNull(AlphaNativeScreen.Offer.parse(wallet, List.of(crypto, receive), 2));
        assertNull(AlphaNativeScreen.Offer.parse(wallet, List.of(receive), 2));
        assertNull(AlphaNativeScreen.Offer.parse(wallet, List.of(nativeAction("wallet", "wallet-sections", "button", "Send")), 2));
    }

    @Test public void scopesPrivateAlbumsAndPlaybackToTheVisiblePhotosLayer() throws Exception {
        var photos = new ComponentName("ai.alphacompute.native.photos", "ai.alphacompute.nativeapp.photos.PhotosActivity");
        var album = nativeAction("photos", "photos-albums", "button", "Open album in position 1");
        assertNotNull(AlphaNativeScreen.Offer.parse(photos, List.of(album), 1));
        var item = nativeAction("photos", "photos-album", "button", "Open item in position 83");
        var opened = AlphaNativeScreen.Offer.parse(photos, List.of(item), 2);
        assertNotNull(opened);
        JSONObject metadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, opened));
        assertEquals("outward", metadata.getJSONObject("screen").getJSONArray("controls").getJSONObject(0).getString("consequence"));
        assertNull(AlphaNativeScreen.Offer.parse(photos, List.of(nativeAction("photos", "photos-albums", "button", "Open item in position 83")), 2));
        item.getExtras().putString("uri", "private");
        assertNull(AlphaNativeScreen.Offer.parse(photos, List.of(item), 3));
        assertNotNull(AlphaNativeScreen.Offer.parse(photos, List.of(nativeAction("photos", "photos-info", "button", "Close info")), 4));
        assertNull(AlphaNativeScreen.Offer.parse(photos, List.of(nativeAction("photos", "photos-viewer", "button", "Share")), 5));
        var position = nativeAction("photos", "photos-viewer", "field", "Video position");
        var play = nativeAction("photos", "photos-viewer", "button", "Play");
        var paused = AlphaNativeScreen.Offer.parse(photos, List.of(play, position), 6);
        assertNotNull(paused);
        var seek = new JSONObject().put("lease", "00000000-0000-4000-8000-000000000001")
            .put("role", "field").put("label", "Video position");
        assertNotNull(paused.measured(AlphaNativeScreen.Operation.parse(seek.put("value", "1.2"))));
        assertNull(paused.measured(AlphaNativeScreen.Operation.parse(seek.put("value", "1.23"))));
        assertNull(AlphaNativeScreen.Offer.parse(photos, List.of(position), 7));
        assertNull(AlphaNativeScreen.Offer.parse(photos, List.of(play, position, nativeAction("photos", "photos-viewer", "button", "Pause")), 7));
        var video = "photos-video-viewer";
        var closeVideo = nativeAction("photos", video, "button", "Close video");
        var clip = AlphaNativeScreen.Offer.parse(photos, List.of(closeVideo,
            nativeAction("photos", video, "button", "Play"), nativeAction("photos", video, "field", "Video position")), 8);
        assertNotNull(clip);
        assertTrue(clip.summary().startsWith("Video viewer"));
        assertNull(clip.measured(AlphaNativeScreen.Operation.parse(seek.put("value", "1.23"))));
        assertNull(AlphaNativeScreen.Offer.parse(photos, List.of(closeVideo, nativeAction("photos", video, "button", "Photo info")), 8));
        assertNull(AlphaNativeScreen.Offer.parse(photos, List.of(closeVideo, nativeAction("photos", video, "button", "Share")), 8));
        var info = AlphaNativeScreen.Offer.parse(photos, List.of(nativeAction("photos", "photos-video-info", "button", "Close video info")), 8);
        assertNotNull(info);
        assertTrue(info.summary().startsWith("Video info"));
        position.getExtras().putString("value", "1.2");
        assertNull(AlphaNativeScreen.Offer.parse(photos, List.of(play, position), 8));
    }

    @Test public void bindsSlackDraftReviewToTheLoadedConversationOrThread() throws Exception {
        var slack = new ComponentName("ai.alphacompute.native.slack", "ai.alphacompute.nativeapp.slack.SlackActivity");
        var person = nativeAction("slack", "slack-new-dm", "field", "Find a person");
        assertNotNull(AlphaNativeScreen.Offer.parse(slack, List.of(person), 1));
        assertNotNull(AlphaNativeScreen.Offer.parse(slack, List.of(nativeAction("slack", "slack-conversation", "button", "Open thread")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(slack, List.of(nativeAction("slack", "slack-thread", "button", "Open thread")), 1));
        for (String layer : List.of("slack-conversation", "slack-thread")) {
            var draft = nativeAction("slack", layer, "field", "Message");
            var offer = AlphaNativeScreen.Offer.parse(slack, List.of(draft), 2);
            assertNotNull(offer);
            JSONObject metadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, offer));
            assertEquals("destructive", metadata.getJSONObject("screen").getJSONArray("controls").getJSONObject(0).getString("consequence"));
            assertNull(AlphaNativeScreen.Offer.parse(slack, List.of(draft, person), 2));
            assertNull(AlphaNativeScreen.Offer.parse(slack, List.of(draft, nativeAction("slack", layer, "button", "Send")), 2));
        }
    }

    @Test public void publicAccessNoticesDescribeOnlyTheMountedHeadingAndExposeNoAction() throws Exception {
        record Notice(String view, String activity, String layer, String title) {}
        for (var notice : List.of(
            new Notice("inbox", "InboxActivity", "inbox-signed-out", "Sign in to Alpha"),
            new Notice("contacts", "ContactsActivity", "contacts-permission", "Contacts off"),
            new Notice("camera", "CameraActivity", "camera-permission", "Allow camera access"))) {
            var view = notice.view();
            var component = new ComponentName("ai.alphacompute.native." + view,
                "ai.alphacompute.nativeapp." + view + "." + notice.activity());
            var heading = nativeAction(view, notice.layer(), "heading", notice.title());
            var offer = AlphaNativeScreen.Offer.parse(component, List.of(heading), 1);
            assertEquals(notice.title(), offer.summary());
            assertTrue(offer.actions().isEmpty());
            JSONObject metadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, offer));
            assertEquals(0, metadata.getJSONObject("screen").getJSONArray("controls").length());
            assertEquals(notice.title(), metadata.getJSONObject("screen").getString("text"));
            var button = nativeAction(view, notice.layer(), "button", notice.title());
            assertNull(AlphaNativeScreen.Offer.parse(component, List.of(button), 1));
            assertNull(AlphaNativeScreen.Offer.parse(component, List.of(heading, nativeAction(view, notice.layer(), "button", "Allow")), 1));
            assertNull(AlphaNativeScreen.Offer.parse(component, List.of(nativeAction(view, notice.layer(), "heading", "Private")), 1));
            assertNull(AlphaNativeScreen.Offer.parse(component, List.of(nativeAction(view, "other", "heading", notice.title())), 1));
            heading.getExtras().putString("value", "Private");
            assertNull(AlphaNativeScreen.Offer.parse(component, List.of(heading), 1));
        }
    }

    // spec/app/inbox/drafts.md, "Story: Write a message"
    @Test public void reviewsTheExactReplacementInAnOpenReplyOrForwardWithoutSending() throws Exception {
        var inbox = new ComponentName("ai.alphacompute.inbox", AlphaSuitePolicy.SUITE_ACTIVITY);
        var request = new JSONObject().put("lease", "00000000-0000-4000-8000-000000000001").put("role", "field");
        for (var draft : Map.of("inbox-reply", "Reply", "inbox-reply-all", "Reply all", "inbox-forward", "Forward").entrySet()) {
            var extras = new Bundle();
            extras.putString(SuiteScreenObservation.OFFER, """
                {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"%s","revision":8,"controls":[
                  {"role":"field","label":"Subject","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                  {"role":"field","label":"Message","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
                """.formatted(draft.getKey()));
            var host = new DirectAction.Builder(SuiteScreenObservation.APP_ACTION).setExtras(extras).build();
            var offer = AlphaNativeScreen.Offer.parse(inbox, List.of(host), 1);
            assertNotNull(offer);
            var screen = AlphaNativeScreen.metadata(offer, null, null, 0L).getJSONObject("screen");
            assertEquals(draft.getValue(), screen.getString("text"));
            var controls = screen.getJSONArray("controls");
            assertEquals(2, controls.length());
            for (int index = 0; index < controls.length(); index++) {
                var control = controls.getJSONObject(index);
                assertEquals("destructive", control.getString("consequence"));
                assertFalse(control.has("value"));
                assertFalse(control.has("id"));
                String label = control.getString("label");
                String text = "Message".equals(label) ? "  Here it is.\n\tThank you!  " : "Revised subject";
                var fill = AlphaNativeScreen.Operation.parse(request.put("label", label).put("value", text));
                assertNotNull(offer.measured(fill));
                String review = fill.draftReviewDetail(offer.view(), offer.layer());
                assertTrue(review.startsWith(text + "\n\n"));
                assertTrue(review.contains("won’t send the email"));
                assertEquals("inbox-forward".equals(offer.layer()) && "Message".equals(label), review.contains("forwarded text"));
            }
            assertNull(offer.measured(AlphaNativeScreen.Operation.parse(request.put("label", "To"))));
        }
        for (var draft : Map.of("inbox-compose", "Compose email", "inbox-reply", "Reply",
            "inbox-reply-all", "Reply all", "inbox-forward", "Forward").entrySet()) {
            var extras = new Bundle();
            extras.putString(SuiteScreenObservation.OFFER, """
                {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"%s","revision":9,"controls":[
                  {"role":"button","label":"Cc and Bcc","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"},
                  {"role":"field","label":"To","consequence":"outward","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                  {"role":"field","label":"Cc","consequence":"outward","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"},
                  {"role":"field","label":"Bcc","consequence":"outward","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4"}]}
                """.formatted(draft.getKey()));
            var host = new DirectAction.Builder(SuiteScreenObservation.APP_ACTION).setExtras(extras).build();
            var offer = AlphaNativeScreen.Offer.parse(inbox, List.of(host), 2);
            assertNotNull(offer);
            var metadata = AlphaNativeScreen.metadata(offer, null, null, 0L);
            var screen = metadata.getJSONObject("screen");
            assertEquals(draft.getValue(), screen.getString("text"));
            var controls = screen.getJSONArray("controls");
            assertEquals(4, controls.length());
            assertFalse(controls.getJSONObject(0).has("consequence"));
            var press = new JSONObject().put("lease", request.getString("lease")).put("role", "button");
            assertNotNull(offer.measured(AlphaNativeScreen.Operation.parse(press.put("label", "Cc and Bcc"))));
            assertNull(offer.measured(AlphaNativeScreen.Operation.parse(press.put("label", "Send"))));
            for (int index = 1; index < controls.length(); index++) {
                var control = controls.getJSONObject(index);
                assertEquals("outward", control.getString("consequence"));
                assertFalse(control.has("id"));
                assertFalse(control.has("value"));
                String label = control.getString("label");
                String address = "dana@example.org";
                var fill = AlphaNativeScreen.Operation.parse(request.put("label", label).put("value", address));
                assertNotNull(offer.measured(fill));
                var turn = new AlphaCoreScreenTurn("conversation", "room", "Fill " + label + " with " + address,
                    new AlphaNativeScreen.Description(metadata, offer.summary(), () -> true), () -> true, () -> true,
                    ignored -> {}, (title, detail, choose) -> {
                        assertTrue(title.contains(label));
                        assertTrue(detail.startsWith(address + "\n\n"));
                        assertTrue(detail.contains("won’t send the email"));
                        choose.accept(true);
                    }, () -> () -> {});
                assertFalse(turn.consumeActionReview(fill));
                turn.review(fill.draftReviewTitle(), fill.draftReviewDetail(offer.view(), offer.layer()), fill,
                    approved -> assertEquals(Boolean.TRUE, approved));
                assertFalse(turn.consumeActionReview(AlphaNativeScreen.Operation.parse(request.put("value", ""))));
                assertFalse(turn.consumeActionReview(AlphaNativeScreen.Operation.parse(request.put("value", address)
                    .put("label", "To".equals(label) ? "Bcc" : "To"))));
                assertTrue(turn.consumeActionReview(fill));
                assertFalse(turn.consumeActionReview(fill));
            }
        }
    }

    @Config(shadows = NativeActions.class)
    @Test public void distinguishesMailboxNavigationFromChangesToAnOpenEmail() throws Exception {
        var inbox = new ComponentName("ai.alphacompute.native.inbox", "ai.alphacompute.nativeapp.inbox.InboxActivity");
        var standalone = new ComponentName("ai.alphacompute.inbox", AlphaSuitePolicy.SUITE_ACTIVITY);
        String emailLabel = "Open email in position 2";
        var press = AlphaNativeScreen.Operation.parse(new JSONObject().put("lease", "00000000-0000-4000-8000-000000000001")
            .put("role", "button").put("label", emailLabel));
        var extras = new Bundle();
        extras.putString(SuiteScreenObservation.OFFER, """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-list","revision":7,"controls":[
              {"role":"button","label":"Open email in position 2","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """);
        var host = new DirectAction.Builder(SuiteScreenObservation.APP_ACTION).setExtras(extras).build();
        var list = AlphaNativeScreen.Offer.parse(standalone, List.of(host), 1);
        assertNotNull(list);
        assertNotNull(list.measured(press));
        var row = AlphaNativeScreen.metadata(list, null, null, 0L).getJSONObject("screen").getJSONArray("controls").getJSONObject(0);
        assertEquals("destructive", row.getString("consequence"));
        assertEquals(emailLabel, row.getString("label"));
        assertFalse(row.has("id"));
        assertFalse(row.has("value"));
        String warning = press.draftReviewDetail(list.view(), list.layer());
        assertTrue(warning.contains("on this phone"));
        assertTrue(warning.contains("Gmail may mark it as read"));
        assertTrue(warning.contains("Remote images may load if you allow them"));
        assertNull(AlphaNativeScreen.Offer.parse(inbox, List.of(nativeAction("inbox", "inbox-list", "button", emailLabel)), 1));
        // spec/app/inbox/message.md, "Opening a row reads the exact message chosen while its account may be read"
        String reviewedRow = AlphaIpcContract.REVIEWED_ROW_ROLE;
        for (String layer : List.of("inbox-list", "inbox-search")) {
            var email = nativeAction("inbox", layer, reviewedRow, emailLabel);
            var mailbox = AlphaNativeScreen.Offer.parse(inbox, List.of(email), 3);
            assertNotNull(mailbox);
            assertNotNull(mailbox.measured(press));
            assertEquals(warning, press.draftReviewDetail(mailbox.view(), mailbox.layer()));
            var offered = AlphaNativeScreen.metadata(mailbox, null, null, 0L).getJSONObject("screen").getJSONArray("controls");
            assertEquals(1, offered.length());
            var target = offered.getJSONObject(0);
            assertEquals("button", target.getString("role"));
            assertEquals(emailLabel, target.getString("label"));
            assertEquals("destructive", target.getString("consequence"));
            assertFalse(target.has("id"));
            assertFalse(target.has("value"));
            assertNull(AlphaNativeScreen.Offer.parse(inbox, List.of(nativeAction("inbox", layer, reviewedRow, "New email")), 3));
            assertNull(AlphaNativeScreen.Offer.parse(inbox, List.of(nativeAction("inbox", layer, reviewedRow, "Open email in position 0")), 3));
            email.getExtras().putString("subject", "Private subject");
            assertNull(AlphaNativeScreen.Offer.parse(inbox, List.of(email), 3));
        }
        assertNull(AlphaNativeScreen.Offer.parse(inbox, List.of(nativeAction("inbox", "inbox-message", reviewedRow, emailLabel)), 3));
        try (var hostActivity = Robolectric.buildActivity(Activity.class).setup()) {
            var task = new ComposingControls(hostActivity.get(), false, inbox);
            NativeActions actions = org.robolectric.shadow.api.Shadow.extract(getField(task.screen, "session"));
            try {
                for (boolean approved : List.of(false, true)) {
                    var reply = new AtomicReference<JSONObject>();
                    var email = nativeAction("inbox", "inbox-search", reviewedRow, emailLabel);
                    task.screen.read(null, () -> true, reply::set);
                    actions.reads.remove(0).reply().accept(List.of(email));
                    var screen = reply.get().getJSONObject("screen");
                    var requiresReview = screen.getJSONArray("requiresOwnerReview");
                    assertEquals(1, requiresReview.length());
                    assertEquals(0, requiresReview.getInt(0));
                    var request = new JSONObject().put("lease", screen.getString("lease")).put("role", "button").put("label", emailLabel);
                    var results = new ArrayList<Boolean>();
                    var expected = AlphaNativeScreen.Operation.parse(request);
                    task.screen.perform(request, null, () -> null, operation -> approved && expected.equals(operation),
                        () -> true, results::add, () -> results.add(null));
                    task.screen.perform(request, null, () -> null, expected::equals, () -> true, results::add, () -> results.add(null));
                    assertEquals(List.of(approved, false), results);
                    assertEquals(approved ? List.of(email) : List.of(), actions.presses);
                }
            } finally {
                task.overlay.chatClientForTest().close();
            }
        }
        var opened = new Bundle();
        opened.putString(SuiteScreenObservation.OFFER, """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-message","revision":8,"controls":[
              {"role":"button","label":"Back to the list","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """);
        var message = AlphaNativeScreen.Offer.parse(standalone,
            List.of(new DirectAction.Builder(SuiteScreenObservation.APP_ACTION).setExtras(opened).build()), 2);
        assertNotNull(message);
        assertNull(message.measured(press));
        assertNotNull(AlphaNativeScreen.Offer.parse(inbox, List.of(nativeAction("inbox", "inbox-list", "button", "Archive")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(inbox, List.of(nativeAction("inbox", "inbox-message", "button", "Archive")), 2));
        for (String layer : List.of("inbox-list", "inbox-search")) {
            assertNotNull(AlphaNativeScreen.Offer.parse(inbox, List.of(nativeAction("inbox", layer, "button", "Drafts"),
                nativeAction("inbox", layer, "button", "Trash")), 2));
        }
        assertNotNull(AlphaNativeScreen.Offer.parse(inbox, List.of(nativeAction("inbox", "inbox-message", "button", "Forward")), 2));
        assertNull(AlphaNativeScreen.Offer.parse(inbox, List.of(nativeAction("inbox", "inbox-message", "button", "Trash")), 2));
        for (String layer : List.of("inbox-list", "inbox-search", "inbox-message")) {
            String label = layer.equals("inbox-message") ? "Restore to Inbox" : "Undo";
            var change = AlphaNativeScreen.Offer.parse(inbox, List.of(nativeAction("inbox", layer, "button", label)), 2);
            assertNotNull(change);
            JSONObject review = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, change));
            assertEquals("outward", review.getJSONObject("screen").getJSONArray("controls").getJSONObject(0).getString("consequence"));
        }
        assertNull(AlphaNativeScreen.Offer.parse(inbox, List.of(nativeAction("inbox", "inbox-message", "button", "Undo")), 2));
        var subject = nativeAction("inbox", "inbox-compose", "field", "Subject");
        subject.getExtras().putString("value", "internal subject");
        assertNull(AlphaNativeScreen.Offer.parse(inbox, List.of(subject), 1));
        subject.getExtras().remove("value");
        var draft = AlphaNativeScreen.Offer.parse(inbox, List.of(subject, nativeAction("inbox", "inbox-compose", "button", "Close compose")), 3);
        assertNotNull(draft);
        JSONObject metadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, draft));
        assertFalse(metadata.toString().contains("internal subject"));
        var controls = metadata.getJSONObject("screen").getJSONArray("controls");
        assertEquals("destructive", controls.getJSONObject(0).getString("consequence"));
        assertEquals("destructive", controls.getJSONObject(1).getString("consequence"));
        assertNull(AlphaNativeScreen.Offer.parse(inbox, List.of(subject, nativeAction("inbox", "inbox-compose", "button", "Send")), 4));
    }

    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
    @Test public void followsTheStandaloneViewerAndWorkspaceMenusWithoutKeepingTheOpener() throws Exception {
        record Visit(String view, String layer, String opener, String menu) {}
        for (Visit visit : List.of(
            new Visit("photos", "photos-still-viewer", "Photo actions", "photos-viewer-actions"),
            new Visit("photos", "photos-clip-viewer", "Photo actions", "photos-viewer-actions"),
            new Visit("slack", "slack-sections", "Slack options", "slack-options"),
            new Visit("slack", "slack-composer", "Conversation options", "slack-conversation-options")
        )) {
            var activity = new ComponentName("ai.alphacompute." + visit.view(), AlphaSuitePolicy.SUITE_ACTIVITY);
            String field = visit.layer().equals("slack-composer")
                ? ",{\"role\":\"field\",\"label\":\"Message\",\"consequence\":\"destructive\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c1\"}" : "";
            Bundle visible = new Bundle();
            visible.putString(SuiteScreenObservation.OFFER, """
                {"protocol":"ai.alphacompute.screen.v1","view":"%s","layer":"%s","revision":9,"controls":[
                  {"role":"button","label":"%s","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}%s]}
                """.formatted(visit.view(), visit.layer(), visit.opener(), field));
            var host = new DirectAction.Builder(SuiteScreenObservation.APP_ACTION).setExtras(visible).build();
            var before = AlphaNativeScreen.Offer.parse(activity, List.of(host), 1);
            assertNotNull(before);
            var press = AlphaNativeScreen.Operation.parse(new JSONObject().put("lease", "00000000-0000-4000-8000-000000000001")
                .put("role", "button").put("label", visit.opener()));
            assertNotNull(before.measured(press));
            Bundle opened = new Bundle();
            opened.putString(SuiteScreenObservation.OFFER, """
                {"protocol":"ai.alphacompute.screen.v1","view":"%s","layer":"%s","revision":10,"controls":[]}
                """.formatted(visit.view(), visit.menu()));
            var menu = new DirectAction.Builder(SuiteScreenObservation.APP_ACTION).setExtras(opened).build();
            var after = AlphaNativeScreen.Offer.parse(activity, List.of(menu), 2);
            assertNotNull(after);
            var screen = AlphaNativeScreen.metadata(after, null, null, 0L).getJSONObject("screen");
            assertEquals(visit.opener(), screen.getString("text"));
            assertEquals(0, screen.getJSONArray("controls").length());
            assertNull(after.measured(press));
        }
    }

    // spec/app/workflows/automations.md, "Story: Create or edit an automation on a schedule"
    @Test public void reviewsOnlyTheVisibleAutomationEditAndDiscardInStandaloneWorkflows() throws Exception {
        var workflows = new ComponentName("ai.alphacompute.workflows", AlphaSuitePolicy.SUITE_ACTIVITY);
        Bundle extras = new Bundle();
        extras.putString(SuiteScreenObservation.OFFER, """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-automation-draft","revision":9,"controls":[
              {"role":"field","label":"Instructions","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"},
              {"role":"button","label":"Cancel","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """);
        var action = new DirectAction.Builder(SuiteScreenObservation.APP_ACTION).setExtras(extras).build();
        var offer = AlphaNativeScreen.Offer.parse(workflows, List.of(action), 1);
        assertNotNull(offer);
        var screen = AlphaNativeScreen.metadata(offer, null, null, 0L).getJSONObject("screen");
        assertEquals("New automation", screen.getString("text"));
        var controls = screen.getJSONArray("controls");
        assertEquals(2, controls.length());
        for (int i = 0; i < controls.length(); i++) {
            var control = controls.getJSONObject(i);
            assertEquals("destructive", control.getString("consequence"));
            assertFalse(control.has("id"));
            assertFalse(control.has("value"));
        }
        String text = "  Read the notes\n\tKeep the formatting  ";
        var input = new JSONObject().put("lease", "00000000-0000-4000-8000-000000000001")
            .put("role", "field").put("label", "Instructions").put("value", text);
        var fill = AlphaNativeScreen.Operation.parse(input);
        assertNotNull(offer.measured(fill));
        assertEquals(text + "\n\nWorkflows\n\nThis edits the new draft. It won’t save, schedule or run it.",
            fill.draftReviewDetail(offer.view(), offer.layer()));
        assertNull(offer.measured(AlphaNativeScreen.Operation.parse(input.put("label", "Name"))));
        input.remove("value");
        var cancel = AlphaNativeScreen.Operation.parse(input.put("role", "button").put("label", "Cancel"));
        assertNotNull(offer.measured(cancel));
        assertEquals("Workflows\n\nCancel discards the unsaved automation.", cancel.draftReviewDetail(offer.view(), offer.layer()));

        // spec/app/workflows/index.md, "Story: Change a workflow"
        Bundle edited = new Bundle();
        edited.putString(SuiteScreenObservation.OFFER, extras.getString(SuiteScreenObservation.OFFER)
            .replace("workflows-automation-draft", "workflows-rename-edited").replace("Instructions", "Workflow name"));
        var rename = AlphaNativeScreen.Offer.parse(workflows,
            List.of(new DirectAction.Builder(SuiteScreenObservation.APP_ACTION).setExtras(edited).build()), 2);
        assertNotNull(rename);
        var replacement = AlphaNativeScreen.Operation.parse(input.put("role", "field").put("label", "Workflow name").put("value", "Weekly totals"));
        assertNotNull(rename.measured(replacement));
        assertNull(rename.measured(fill));
        assertEquals("Replace the name you typed with “Weekly totals”.\n\nWorkflows\n\nOnly you can save the rename.",
            replacement.draftReviewDetail(rename.view(), rename.layer()));
        assertNotNull(rename.measured(cancel));
        assertEquals("Workflows\n\nCancel discards the name you typed.", cancel.draftReviewDetail(rename.view(), rename.layer()));
        assertFalse(AlphaNativeScreen.metadata(rename, null, null, 0L).toString().contains("Weekly totals"));
    }

    @Test public void offersRoutineFiltersAndReviewedDraftsWithoutSchedulingOrRunning() throws Exception {
        var workflows = new ComponentName("ai.alphacompute.native.workflows", "ai.alphacompute.nativeapp.workflows.WorkflowsActivity");
        var search = nativeAction("workflows", "workflows-filters", "field", "Search routines");
        assertNotNull(AlphaNativeScreen.Offer.parse(workflows, List.of(search), 1));
        var schedules = nativeAction("workflows", "workflows-filters", "selected", "Schedules");
        var paused = nativeAction("workflows", "workflows-filters", "selected", "Paused");
        var active = nativeAction("workflows", "workflows-filters", "button", "Active");
        var approvals = nativeAction("workflows", "workflows-filters", "selected", "Approvals");
        var done = nativeAction("workflows", "workflows-filters", "button", "Done");
        var refresh = nativeAction("workflows", "workflows-filters", "button", "Refresh workflows");
        var choices = AlphaNativeScreen.Offer.parse(workflows, List.of(search, schedules, paused, active, refresh, done), 1);
        assertTrue(choices.summary().contains("Refresh workflows"));
        assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(nativeAction("workflows", "workflows-list", "button", "Refresh workflows")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(nativeAction("workflows", "workflows-filters", "field", "Refresh workflows")), 1));
        assertTrue(choices.summary().contains("Schedules (selected)"));
        assertTrue(choices.summary().contains("Paused (selected)"));
        JSONObject filterMetadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, choices));
        var options = filterMetadata.getJSONObject("screen").getJSONArray("controls");
        assertEquals("option", options.getJSONObject(3).getString("role"));
        assertEquals("selected", options.getJSONObject(2).getString("value"));
        assertNotNull(AlphaNativeScreen.Offer.parse(workflows, List.of(search, approvals, done), 1));
        assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(schedules, approvals), 1));
        assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(approvals, active), 1));
        assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(paused,
            nativeAction("workflows", "workflows-filters", "selected", "All")), 1));
        for (String label : List.of("Approve", "Run now", "Approvals (1)", "Run history (9)")) {
            assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(nativeAction("workflows", "workflows-filters", "button", label)), 1));
        }
        assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(nativeAction("workflows", "workflows-list", "button", "Active")), 1));
        var routine = nativeAction("workflows", "workflows-list", "button", "Open routine in position 2");
        var routineList = AlphaNativeScreen.Offer.parse(workflows, List.of(
            nativeAction("workflows", "workflows-list", "button", "Filter workflows"), routine), 2);
        assertNotNull(routineList);
        assertTrue(routineList.summary().contains("Open routine in position 2"));
        assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(routine,
            nativeAction("workflows", "workflows-list", "button", "Open routine in position 2")), 2));
        for (String label : List.of("Open routine in position 0", "Open routine in position 02", "Open routine in position 2: private")) {
            assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(
                nativeAction("workflows", "workflows-list", "button", label)), 2));
        }
        for (String layer : List.of("workflows-filters", "workflows-add", "workflows-detail", "workflows-editor")) {
            assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(
                nativeAction("workflows", layer, "button", "Open routine in position 2")), 2));
        }
        assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(
            nativeAction("workflows", "workflows-list", "field", "Open routine in position 2")), 2));
        routine.getExtras().putString("routineId", "private-routine");
        assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(routine), 2));
        var back = nativeAction("workflows", "workflows-detail", "button", "Back");
        assertNotNull(AlphaNativeScreen.Offer.parse(workflows, List.of(back), 2));
        for (String label : List.of("Run now", "Approve", "Stop execution", "Edit schedule", "Delete")) {
            assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(back,
                nativeAction("workflows", "workflows-detail", "button", label)), 2));
        }
        var editor = "workflows-editor";
        var daily = nativeAction("workflows", editor, "selected", "Daily");
        var once = nativeAction("workflows", editor, "button", "One-time");
        var cancel = nativeAction("workflows", editor, "button", "Cancel");
        var presets = AlphaNativeScreen.Offer.parse(workflows, List.of(daily, once, cancel,
            nativeAction("workflows", editor, "button", "Review workflow")), 2);
        assertNotNull(presets);
        var controls = AlphaNativeScreen.metadata(presets, null, null, 0L).getJSONObject("screen").getJSONArray("controls");
        assertEquals("option", controls.getJSONObject(0).getString("role"));
        assertEquals("selected", controls.getJSONObject(0).getString("value"));
        assertFalse(controls.getJSONObject(0).has("consequence"));
        assertEquals("option", controls.getJSONObject(1).getString("role"));
        assertEquals("destructive", controls.getJSONObject(1).getString("consequence"));
        assertEquals("destructive", controls.getJSONObject(2).getString("consequence"));
        assertFalse(controls.getJSONObject(3).has("consequence"));
        var press = new JSONObject().put("lease", "2a2892d9-1cd3-4d88-a01a-d26744f13616").put("role", "button");
        assertNull(presets.measured(AlphaNativeScreen.Operation.parse(press.put("label", "Daily"))));
        var chooseOnce = AlphaNativeScreen.Operation.parse(press.put("label", "One-time"));
        assertNotNull(presets.measured(chooseOnce));
        var selectedOnce = nativeAction("workflows", editor, "selected", "One-time");
        var date = nativeAction("workflows", editor, "field", "Date (YYYY-MM-DD)");
        var oneTimeDraft = AlphaNativeScreen.Offer.parse(workflows, List.of(selectedOnce, date), 3);
        assertNotNull(oneTimeDraft);
        assertNull(oneTimeDraft.measured(chooseOnce));
        assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(daily, selectedOnce), 3));
        assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(daily, date), 3));
        assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(once, date), 3));
        assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(nativeAction("workflows", editor, "field", "Daily")), 3));
        for (String label : List.of("One-time", "Cancel")) {
            assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(nativeAction("workflows", "workflows-filters", "button", label)), 3));
        }
        once.getExtras().putString("value", "private schedule");
        assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(once), 3));
        var instructions = nativeAction("workflows", editor, "field", "Instructions");
        var draft = AlphaNativeScreen.Offer.parse(workflows, List.of(instructions, date,
            nativeAction("workflows", "workflows-editor", "field", "Time (e.g. 09:00 or 8:30 AM)")), 2);
        assertNotNull(draft);
        JSONObject metadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, draft));
        for (int i = 0; i < 3; i++) {
            assertEquals("destructive", metadata.getJSONObject("screen").getJSONArray("controls").getJSONObject(i).getString("consequence"));
        }
        assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(instructions, search), 3));
        for (String label : List.of("Save", "Schedule", "Run now")) {
            assertNull(AlphaNativeScreen.Offer.parse(workflows, List.of(instructions,
                nativeAction("workflows", "workflows-editor", "button", label)), 3));
        }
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
        assertEquals(Set.of(fallback), command.layers());
        var read = AlphaNativeScreen.AssistantCommand.parse("Describe the screen");
        assertTrue(read.layers().isEmpty());
        assertSame(read, AlphaNativeScreen.AssistantCommand.parse("What do you see on screen?"));
        assertSame(read, AlphaNativeScreen.AssistantCommand.parse("What controls are visible right now?"));
        assertSame(read, AlphaNativeScreen.AssistantCommand.parse("What do you see?"));
        assertSame(read, AlphaNativeScreen.AssistantCommand.parse("Look at my screen"));
        assertSame(read, AlphaNativeScreen.AssistantCommand.parse("Which panel is open"));
        assertSame(read, AlphaNativeScreen.AssistantCommand.parse("What else is on this screen?"));
        assertSame(read, AlphaNativeScreen.AssistantCommand.parse("Please scroll up, what else can you see on my screen?"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Scroll down — what else is on this screen? Press New"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Scroll down"));
        assertSame(read, AlphaNativeScreen.AssistantCommand.parse("What view is visible right now?"));
        assertSame(read, AlphaNativeScreen.AssistantCommand.parse("Which panel is open and which fields are on it?"));
        assertSame(read, AlphaNativeScreen.AssistantCommand.parse("Please list visible controls."));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("List the visible fields and press New"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Which panel is open and press New"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Describe the screen door"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("What do you see on screen and where am I?"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press Stop listening"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press Send message"));
        var close = nativeAction("assistant", fallback, "button", "Close voice input");
        var prompt = nativeAction("assistant", fallback, "field", "Voice prompt");
        String privateDraft = "  private voice prompt fixture\n";
        prompt.getExtras().putString("value", privateDraft);
        prompt.getExtras().putString("text", privateDraft);
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(prompt), 1));
        prompt.getExtras().remove("value");
        prompt.getExtras().remove("text");
        var fill = (AlphaNativeScreen.AssistantFill) AlphaNativeScreen.AssistantCommand.parse(
            "Fill Voice prompt in the Assistant app with " + privateDraft);
        assertEquals(Set.of(fallback), fill.layers());
        assertEquals(privateDraft, fill.value());
        assertTrue(fill.valid());
        var polite = (AlphaNativeScreen.AssistantFill) AlphaNativeScreen.AssistantCommand.parse(
            " Please fill Voice prompt in the Assistant app with " + privateDraft);
        assertEquals(fill, polite);
        assertFalse(((AlphaNativeScreen.AssistantFill) AlphaNativeScreen.AssistantCommand.parse(
            "Please fill Message Alpha in the Assistant app with\tprivate")).valid());
        assertFalse(((AlphaNativeScreen.AssistantFill) AlphaNativeScreen.AssistantCommand.parse(
            "Please fill Voice prompt in the Assistant app with: private")).valid());
        assertFalse(((AlphaNativeScreen.AssistantFill) AlphaNativeScreen.AssistantCommand.parse(
            "Fill Voice prompt in the Assistant app with")).valid());
        assertEquals(fill, AlphaNativeScreen.AssistantCommand.parse("Can you please fill Voice prompt in the Assistant app with " + privateDraft));
        assertEquals(Set.of("assistant-chat"), AlphaNativeScreen.AssistantCommand.parse("Fill Message Alpha in the Assistant app with draft").layers());
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Fill Voice prompt with draft"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press Voice prompt"));
        var offer = AlphaNativeScreen.Offer.parse(assistant, List.of(close, prompt), 1);
        assertEquals(2, offer.actions().size());
        assertTrue(offer.actions().containsKey(command.control()));
        assertTrue(offer.actions().containsKey(fill.control()));
        assertEquals("Visible controls include Close voice input, Voice prompt.", offer.summary());
        assertEquals("The Assistant app is showing Voice input. Visible controls include Close voice input, Voice prompt.", offer.localAssistantSummary(ScreenRead.CURRENT));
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

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void usesOnlyTheDrawnStandaloneSearchAndKeepsSheetCommandsSeparate() {
        var assistant = new ComponentName("ai.alphacompute.native.assistant", "ai.alphacompute.nativeapp.assistant.AssistantActivity");
        for (var entry : Map.of("Attach", "assistant-chat", "Search chat", "assistant-attach", "Close search", "assistant-search").entrySet()) {
            var label = entry.getKey();
            var press = AlphaNativeScreen.AssistantCommand.parse("Press " + label + " in the Assistant app");
            var offer = AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", entry.getValue(), "button", label)), 1);
            assertEquals(Set.of(offer.layer()), press.layers());
            assertTrue(offer.actions().containsKey(press.control()));
            assertEquals(press, AlphaNativeScreen.AssistantCommand.parse("Please tap " + label + " in the Assistant app"));
            assertEquals(press, AlphaNativeScreen.AssistantCommand.parse("Click " + label + " in the Assistant app"));
            assertNull(AlphaNativeScreen.AssistantCommand.parse("Tap " + label + " on the Ask Alpha sheet"));
            assertNull(AlphaNativeScreen.AssistantCommand.parse("Tap " + label + " in the Assistant app and press Send"));
            assertNull(AlphaNativeScreen.AssistantCommand.parse("Press " + label));
        }
        var field = nativeAction("assistant", "assistant-search", "field", "Search messages");
        var fill = (AlphaNativeScreen.AssistantFill) AlphaNativeScreen.AssistantCommand.parse(
            "Please fill Search messages in the Assistant app with  private");
        var search = AlphaNativeScreen.Offer.parse(assistant, List.of(field), 1);
        assertEquals(" private", fill.value());
        assertEquals(Set.of(search.layer()), fill.layers());
        assertTrue(search.actions().containsKey(fill.control()));
        assertEquals("The Assistant app is showing Search chat. Visible controls include Search messages.", search.localAssistantSummary(ScreenRead.CURRENT));
        assertEquals("The Assistant app is showing Search chat. Field “Search messages”.",
            search.localAssistantSummary(AlphaIpcContract.screenRead("Which fields are available?")));
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", "assistant-chat", "field", "Search messages")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", "assistant-attach", "field", "Message Alpha")), 1));
        var previous = nativeAction("assistant", "assistant-search", "button", "Previous match");
        var next = nativeAction("assistant", "assistant-search", "button", "Next match");
        var close = nativeAction("assistant", "assistant-search", "button", "Close search");
        var controls = List.of(field, previous, next, close);
        var matches = AlphaNativeScreen.Offer.parse(assistant, controls, 2);
        assertEquals("The Assistant app is showing Search chat. Visible controls include Search messages, Previous match, Next match, Close search.",
            matches.localAssistantSummary(ScreenRead.CURRENT));
        for (String label : List.of("Previous match", "Next match")) {
            String scoped = "Press " + label + " in the Assistant app";
            var move = AlphaNativeScreen.AssistantCommand.parse(scoped);
            assertTrue(move.appOnly());
            assertEquals(Set.of(matches.layer()), move.layers());
            assertTrue(matches.actions().containsKey(move.control()));
            assertFalse(search.actions().containsKey(move.control()));
            assertNull(AlphaNativeScreen.AssistantCommand.parse("Press " + label));
            assertNull(AlphaNativeScreen.AssistantCommand.parse(scoped + " and send"));
            assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", "assistant-chat", "button", label)), 2));
        }
        for (var missing : controls) {
            var incomplete = new ArrayList<>(controls);
            incomplete.remove(missing);
            assertNull(AlphaNativeScreen.Offer.parse(assistant, incomplete, 2));
        }
        assertNotNull(AlphaNativeScreen.Offer.parse(assistant, List.of(field, close), 3));
        for (String key : List.of("query", "text", "count", "turnId")) {
            next.getExtras().putString(key, "private");
            assertNull(AlphaNativeScreen.Offer.parse(assistant, controls, 3));
            next.getExtras().remove(key);
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Config(shadows = NativeActions.class)
    @Test public void admitsAssistantNewOnlyAsTheExactDrawnDrawerButton() throws Exception {
        var assistant = new ComponentName("ai.alphacompute.native.assistant", "ai.alphacompute.nativeapp.assistant.AssistantActivity");
        var wrong = new ComponentName(assistant.getPackageName(), "ai.alphacompute.nativeapp.assistant.OtherActivity");
        var drawer = "assistant-threads";
        var command = AlphaNativeScreen.AssistantCommand.parse("Press New");
        assertEquals(Set.of(drawer), command.layers());
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press New thread"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press New and send a message"));
        var close = nativeAction("assistant", drawer, "button", "Close threads");
        var create = nativeAction("assistant", drawer, "button", "New");
        var offer = AlphaNativeScreen.Offer.parse(assistant, List.of(close, create), 1);
        assertTrue(offer.actions().containsKey(command.control()));
        assertEquals("Visible controls include Close threads, New.", offer.summary());
        assertEquals("The Assistant app is showing Threads. Visible controls include Close threads, New.", offer.localAssistantSummary(ScreenRead.CURRENT));
        assertEquals("I haven’t scrolled. " + offer.localAssistantSummary(ScreenRead.CURRENT),
            AlphaIpcContract.screenRead("Scroll down — what else is on this screen?").reply(offer.localAssistantSummary(ScreenRead.CURRENT)));
        assertFalse(AlphaNativeScreen.Offer.parse(assistant, List.of(close), 1).actions().containsKey(command.control()));
        assertNull(AlphaNativeScreen.Offer.parse(wrong, List.of(close, create), 1));
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", "assistant-chat", "button", "New")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", drawer, "field", "New")), 1));
        var read = AlphaNativeScreen.AssistantCommand.parse("What controls are visible right now?");
        var status = AlphaNativeScreen.AssistantCommand.parse("Press Runtime status");
        assertEquals(Set.of("assistant-chat", drawer), status.layers());
        assertFalse(status.appOnly());
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press Runtime status in the Assistant app"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press Runtime status and New"));
        var fromDrawer = nativeAction("assistant", drawer, "button", "Runtime status");
        var fromChat = nativeAction("assistant", "assistant-chat", "button", "Runtime status");
        var closeStatus = nativeAction("assistant", "assistant-runtime", "button", "Close runtime status");
        var threads = List.of(close, create, fromDrawer);
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(close, create, fromChat), 1));
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", drawer, "field", "Runtime status")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", "assistant-runtime", "button", "Runtime status")), 1));
        try (var host = Robolectric.buildActivity(Activity.class).setup()) {
            var task = new ComposingControls(host.get(), false, assistant);
            NativeActions android = org.robolectric.shadow.api.Shadow.extract(getField(task.screen, "session"));
            var replies = new ArrayList<String>();
            var current = new AtomicReference<BooleanSupplier>();
            BiConsumer<String, BooleanSupplier> report = (text, guard) -> {
                replies.add(text);
                current.set(guard);
            };
            task.visit.localAssistantControl(read, ScreenRead.CURRENT, () -> true, report);
            android.reads.remove(0).reply().accept(threads);
            String summary = replies.remove(0);
            assertEquals("The Assistant app is showing Threads. Visible controls include Close threads, New, Runtime status.", summary);
            var ready = new AtomicReference<Consumer<JSONObject>>();
            var calls = new ArrayList<String>();
            try (var speech = new AlphaOverlayChatClient(host.get(), task.overlay, (plugin, method, id, options, resolve, reject) -> {
                calls.add(method);
                if ("synthesizeLocal".equals(method)) ready.set(resolve);
                else resolve.accept(new JSONObject());
                return true;
            })) {
                assertTrue(speech.speakText(summary, current.get()));
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(List.of("synthesizeLocal"), calls);
                task.screen.invalidate(task.id);
                ready.get().accept(new JSONObject().put("playbackId", "threads"));
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(List.of("synthesizeLocal", "cancel", "stopPlayback"), calls);
                assertFalse(speech.isVoicePlaybackActive());
            }
            task.visit.localAssistantControl(status, ScreenRead.NONE, () -> true, report);
            android.reads.remove(0).reply().accept(List.of(close, create));
            assertTrue(android.presses.isEmpty());
            assertEquals("That control isn’t available on the Assistant app’s current screen.", replies.remove(0));
            task.visit.localAssistantControl(status, ScreenRead.NONE, () -> true, report);
            android.reads.remove(0).reply().accept(threads);
            assertEquals(List.of(fromDrawer), android.presses);
            assertNull(current.get());
            task.visit.localAssistantControl(read, ScreenRead.CURRENT, () -> true, report);
            android.reads.remove(0).reply().accept(List.of(closeStatus));
            assertEquals(List.of("Done.", "The Assistant app is showing Runtime status. Visible controls include Close runtime status."), replies);
            var runtime = current.get();
            assertTrue(runtime.getAsBoolean());
            task.visit.localAssistantControl(AlphaNativeScreen.AssistantCommand.parse("Press Close runtime status"), ScreenRead.NONE, () -> true, report);
            android.reads.remove(0).reply().accept(List.of(closeStatus));
            assertFalse(runtime.getAsBoolean());
            task.visit.localAssistantControl(status, ScreenRead.NONE, () -> true, report);
            android.reads.remove(0).reply().accept(List.of(fromChat));
            assertEquals(List.of(fromDrawer, closeStatus, fromChat), android.presses);
            task.overlay.chatClientForTest().close();
        }
    }

    private static void assertDecisionTarget(View target) {
        int minimum = Math.round(48 * target.getResources().getDisplayMetrics().density);
        assertTrue(target instanceof android.widget.Button);
        assertTrue(target.isFocusable());
        assertTrue(target.getMinimumHeight() >= minimum);
        assertTrue(target.getFilterTouchesWhenObscured());
    }

    @Test public void resetFromSettingsIsSingleUseAndKeepsProtectedSettingsHidden() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        var users = shadowOf(app.getSystemService(android.os.UserManager.class));
        users.setUserForeground(true);
        var owner = new ai.alphacompute.alphaphone.AlphaAgentService.Session(5, "owner");
        var current = new AtomicReference<>(owner);
        var overlay = new AlphaFloatingOverlayController(app, current::get);
        var client = overlay.chatClientForTest();
        try {
            overlay.onForegroundWindowChanged("ai.alphacompute.os.settings", "AlphaSettingsHubActivity", true, true);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(overlay.isSensitiveHidden());
            String ticket = overlay.resetFromSettings(false, null).getString("token");
            assertNotNull(ticket);
            current.set(new ai.alphacompute.alphaphone.AlphaAgentService.Session(6, "owner"));
            assertEquals("stale", overlay.resetFromSettings(true, ticket).getString("reason"));
            current.set(owner);
            ticket = overlay.resetFromSettings(false, null).getString("token");
            users.setUserForeground(false);
            assertEquals("unavailable", overlay.resetFromSettings(true, ticket).getString("reason"));
            users.setUserForeground(true);
            ticket = overlay.resetFromSettings(false, null).getString("token");
            client.startNewConversation();
            assertEquals("stale", overlay.resetFromSettings(true, ticket).getString("reason"));
            setField(overlay, "turnInFlight", true);
            assertEquals("busy", overlay.resetFromSettings(false, null).getString("reason"));
            setField(overlay, "turnInFlight", false);
            var field = new EditText(app);
            field.setText("draft");
            setField(overlay, "inputField", field);
            assertEquals("busy", overlay.resetFromSettings(false, null).getString("reason"));
            assertEquals("draft", field.getText().toString());
            setField(overlay, "inputField", null);
            ticket = overlay.resetFromSettings(false, null).getString("token");
            java.util.ArrayDeque<Object> queue = getField(overlay, "queuedReviews");
            queue.add(new Object());
            assertEquals("busy", overlay.resetFromSettings(true, ticket).getString("reason"));
            assertEquals(1, queue.size());
            queue.clear();
            assertNull(AlphaOverlayReset.read(app, owner));
            client.adoptConversation("old-thread");
            ticket = overlay.resetFromSettings(false, null).getString("token");
            assertTrue(overlay.resetFromSettings(true, ticket).getBoolean("ok"));
            assertFalse(overlay.resetFromSettings(true, ticket).getBoolean("ok"));
            assertTrue(client.draftRoute().fresh());
            assertTrue(client.draftRoute().handed().isEmpty());
            assertTrue(AlphaOverlayReset.read(app, owner).fresh());
            assertTrue(overlay.isSensitiveHidden());
            assertNull(overlay.chatHeight());
            assertNull(getField(overlay, "capturedScreen"));
        } finally {
            users.setUserForeground(true);
            client.close();
        }
    }

    @Test public void resetRoutePersistsAcrossEpochsButNotOwnersAndRejectsLateBindings() throws Exception {
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        var owner = new ai.alphacompute.alphaphone.AlphaAgentService.Session(7, "first");
        var restarted = new ai.alphacompute.alphaphone.AlphaAgentService.Session(9, "first");
        var other = new ai.alphacompute.alphaphone.AlphaAgentService.Session(8, "second");
        assertTrue(AlphaOverlayReset.begin(app, owner, () -> true));
        var pending = AlphaOverlayReset.read(app, restarted);
        assertTrue(pending.fresh());
        assertNull(AlphaOverlayReset.read(app, other));
        assertFalse(AlphaOverlayReset.bind(app, owner, pending, "stale-visit", () -> false));
        assertEquals(pending, AlphaOverlayReset.read(app, restarted));
        assertTrue(AlphaOverlayReset.bind(app, restarted, pending, "fresh-thread", () -> true));
        var saved = AlphaOverlayReset.read(app, owner);
        assertEquals("fresh-thread", saved.conversation());
        assertTrue(AlphaOverlayReset.begin(app, restarted, () -> true));
        assertFalse(AlphaOverlayReset.bind(app, restarted, saved, "late", () -> true));
        assertTrue(AlphaOverlayReset.read(app, restarted).fresh());
    }

    @Test public void screenContextButtonRequiresACurrentOwnerAndPreservesUnsubmittedWords() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host = activity.get();
            shadowOf(host.getApplication().getSystemService(android.os.UserManager.class)).setUserForeground(true);
            var owner = new ai.alphacompute.alphaphone.AlphaAgentService.Session(5, "owner");
            var serving = new AtomicReference<>(owner);
            var overlay = new AlphaFloatingOverlayController(host, serving::get);
            var sheet = new LinearLayout(host);
            var tray = new LinearLayout(host);
            var input = new EditText(host);
            android.widget.Button button = callInstanceMethod(overlay, "decisionButton",
                from(Context.class, host), from(String.class, ""), from(boolean.class, false));
            android.widget.Button option = callInstanceMethod(overlay, "decisionButton",
                from(Context.class, host), from(String.class, "Take screenshot"), from(boolean.class, false));
            sheet.addView(input);
            sheet.addView(tray);
            tray.addView(option);
            tray.addView(button);
            host.setContentView(sheet);
            activity.visible();
            setField(overlay, "mode", AlphaFloatingOverlayController.Mode.SHEET);
            setField(overlay, "keyguardHidden", false);
            setField(overlay, "sheetPresentation", new Object());
            setField(overlay, "rootView", sheet);
            setField(overlay, "sheetCard", sheet);
            setField(overlay, "inputField", input);
            setField(overlay, "attachMediaSheet", tray);
            setField(overlay, "screenContextButton", button);
            setField(overlay, "screenshotChoice", option);
            var tile = new LinearLayout(host);
            tray.addView(tile);
            setField(overlay, "attachScreenshotTile", tile);
            var access = new AtomicReference<>(AlphaScreenContextActivity.Access.REQUESTABLE);
            java.util.function.Supplier<AlphaScreenContextActivity.Access> readAccess = access::get;
            Runnable bindTile = () -> callInstanceMethod(overlay, "bindScreenTile",
                from(java.util.function.Supplier.class, readAccess));
            java.util.function.Predicate<AlphaScreenContextActivity.Access> bind = permission -> callInstanceMethod(overlay,
                "bindScreenContextButton", from(AlphaScreenContextActivity.Access.class, permission));
            try {
                overlay.setSeeScreenEnabledForTest(true);
                callInstanceMethod(overlay, "hideScreenOptions");
                bindTile.run();
                assertTrue(tile.isLongClickable());
                var longClick = android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK;
                assertTrue(tile.createAccessibilityNodeInfo().getActionList().stream().anyMatch(action ->
                    action.getId() == longClick && "Screen access options".contentEquals(String.valueOf(action.getLabel()))));
                serving.set(new ai.alphacompute.alphaphone.AlphaAgentService.Session(6, "other"));
                assertTrue(tile.performLongClick());
                assertTrue(tile.performClick());
                assertTrue(tray.isShown());
                assertFalse(button.isShown());
                serving.set(owner);
                assertTrue(tile.performAccessibilityAction(longClick, null));
                assertTrue(option.isShown());
                assertTrue(button.isShown());
                assertEquals(0, overlay.pendingAttachmentCount());
                assertNull(shadowOf(host).getNextStartedActivity());
                callInstanceMethod(overlay, "hideScreenOptions");
                access.set(AlphaScreenContextActivity.Access.BLOCKED);
                assertTrue(tile.performLongClick());
                assertTrue(option.isShown());
                assertTrue(button.isShown());
                assertFalse(button.isEnabled());
                callInstanceMethod(overlay, "hideScreenOptions");
                access.set(AlphaScreenContextActivity.Access.GRANTED);
                bindTile.run();
                assertFalse(tile.isLongClickable());
                assertTrue(bind.test(AlphaScreenContextActivity.Access.REQUESTABLE));
                assertDecisionTarget(button);
                assertDecisionTarget(option);
                assertTrue(option.isShown());
                assertTrue(button.isShown());
                assertTrue(button.isEnabled());
                assertEquals("Let Alpha read the screen", button.getText().toString());
                callInstanceMethod(overlay, "hideScreenOptions");
                assertFalse(button.isShown());
                assertFalse(button.hasOnClickListeners());
                assertFalse(option.isShown());
                assertFalse(option.hasOnClickListeners());
                assertTrue(bind.test(AlphaScreenContextActivity.Access.REQUESTABLE));
                input.setText(" keep this question ");
                button.performClick();
                assertEquals(" keep this question ", input.getText().toString());
                assertNull(shadowOf(host).getNextStartedActivity());
                input.setText("");
                serving.set(new ai.alphacompute.alphaphone.AlphaAgentService.Session(6, "owner"));
                button.performClick();
                assertTrue(option.performClick());
                assertTrue(button.isShown());
                serving.set(null);
                assertTrue(bind.test(AlphaScreenContextActivity.Access.REQUESTABLE));
                assertEquals("Connect to Alpha to use screen options.", org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
                assertFalse(button.isShown());
                assertFalse(option.isShown());
                assertFalse(option.hasOnClickListeners());
                assertTrue(bind.test(AlphaScreenContextActivity.Access.BLOCKED));
                assertFalse(option.isShown());
                serving.set(owner);
                assertTrue(bind.test(AlphaScreenContextActivity.Access.BLOCKED));
                assertFalse(button.isEnabled());
                assertFalse(button.hasOnClickListeners());
                assertTrue(option.isShown());
                overlay.chatClientForTest().adoptConversation("another-thread");
                assertTrue(option.performClick());
                assertTrue(option.isShown());
                assertFalse(bind.test(AlphaScreenContextActivity.Access.GRANTED));
                assertFalse(button.isShown());
                assertFalse(option.isShown());
                assertTrue(bind.test(AlphaScreenContextActivity.Access.REQUESTABLE));
                overlay.setSeeScreenEnabledForTest(false);
                assertFalse(button.isShown());
                assertFalse(button.hasOnClickListeners());
                assertFalse(option.isShown());
                assertFalse(option.hasOnClickListeners());
                assertNull(shadowOf(host).getNextStartedActivity());
                overlay.setSeeScreenEnabledForTest(true);
                input.setText("Keep this draft");
                assertTrue(bind.test(AlphaScreenContextActivity.Access.REQUESTABLE));
                assertTrue(option.performClick());
                assertFalse(tray.isShown());
                assertEquals("Keep this draft", input.getText().toString());
                assertNull(shadowOf(host).getNextStartedActivity());
            } finally {
                overlay.chatClientForTest().close();
            }
        }
    }

    @Test public void disablingSeeScreenCancelsAWaitingPlatformDecision() {
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        var overlay = new AlphaFloatingOverlayController(app, () -> null);
        var results = new ArrayList<AlphaScreenContextActivity.Access>();
        var pending = new AlphaScreenContextActivity.Request(() -> true, results::add);
        org.robolectric.util.ReflectionHelpers.setStaticField(AlphaScreenContextActivity.class, "pending", pending);
        try {
            overlay.setSeeScreenEnabledForTest(true);
            var session = new AlphaVoiceInteractionSession(app, new AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool(app));
            var visit = session.new CoreAssistVisit();
            setField(session, "coreAssistVisit", visit);
            setField(overlay, "coreAssistVisit", visit);
            setField(visit, "admittedOwnedApp", true);
            var ambient = overlay.ambientScreenConsent();
            assertTrue(ambient.getAsBoolean());
            var previous = overlay.currentAssistConsent(visit);
            assertTrue(previous.getAsBoolean());
            setField(overlay, "screenConsentHidden", true);
            overlay.setSeeScreenEnabledForTest(false);
            assertFalse(previous.getAsBoolean());
            assertFalse(visit.hasAdmittedOwnedApp());
            var disabled = overlay.currentAssistConsent(visit);
            var withheld = overlay.ambientScreenConsent();
            assertFalse(ambient.getAsBoolean());
            overlay.setSeeScreenEnabledForTest(true);
            assertFalse(ambient.getAsBoolean());
            assertFalse(withheld.getAsBoolean());
            assertTrue(overlay.ambientScreenConsent().getAsBoolean());
            assertFalse(previous.getAsBoolean());
            assertFalse(disabled.getAsBoolean());
            var resumed = overlay.currentAssistConsent(visit);
            assertTrue(resumed.getAsBoolean());
            setField(overlay, "coreAssistVisit", null);
            assertFalse(resumed.getAsBoolean());
            pending.complete(AlphaScreenContextActivity.Access.GRANTED);
            assertEquals(List.of(AlphaScreenContextActivity.Access.HIDDEN), results);
        } finally {
            AlphaScreenContextActivity.cancel();
            overlay.chatClientForTest().close();
        }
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
            TextView prompt = getField(overlay, "leasePromptText");
            assertEquals("Allow Alpha up to 6 steps in Site for 1 minute?", prompt.getText().toString());
            assertEquals("Allow Alpha up to 6 steps in Site for 1 minute", staleAllow.getContentDescription().toString());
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

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void presentsACoreScreenReviewAheadOfAVisibleProposal() throws Exception {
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

            View oldSend = reviewButton(messages, "Send");
            var turn = new AlphaCoreScreenTurn("conversation", "room", "Press Done",
                new AlphaNativeScreen.Description(new JSONObject(), "Synthetic", () -> true), () -> true, () -> true,
                ignored -> {}, overlay::onScreenReview, () -> () -> {});
            turn.review("Press Done?", "Synthetic", null, screenChoices::add);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals("Press Done?", messageText(messages.getChildAt(messages.getChildCount() - 1)));
            assertTrue(Boolean.TRUE.equals(getField(overlay, "pendingScreenReviewRequiresCoreVisit")));
            assertTrue(proposalChoices.isEmpty());

            oldApprove.performClick();
            oldDecline.performClick();
            assertTrue(screenChoices.isEmpty());
            View screenDecline = reviewButton(messages, "Decline");
            oldSend.performClick();
            assertTrue(screenChoices.isEmpty());
            assertTrue(reviewButton(messages, "Approve").performClick());
            assertEquals(List.of(true), screenChoices);
            assertEquals("Send to Slack?", messageText(messages.getChildAt(messages.getChildCount() - 1)));
            assertEquals("slack-1", getField(overlay, "pendingReviewId"));
            oldApprove.performClick();
            assertTrue(proposalChoices.isEmpty());

            screenDecline.performClick();
            oldDecline.performClick();
            oldSend.performClick();
            assertTrue(proposalChoices.isEmpty());
            assertTrue(reviewButton(messages, "Cancel").performClick());
            assertEquals(List.of(false), proposalChoices);

            turn.review("Press Done?", "Synthetic", null, screenChoices::add);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(reviewButton(messages, "Decline").performClick());
            assertEquals(List.of(true, false), screenChoices);

            var lease = "00000000-0000-4000-8000-000000000001";
            var input = new JSONObject().put("lease", lease).put("role", "field").put("label", "Folder name").put("value", "Trips");
            var fill = AlphaNativeScreen.Operation.parse(input);
            var cancel = AlphaNativeScreen.Operation.parse(new JSONObject().put("lease", lease).put("role", "button").put("label", "Cancel"));
            var detail = fill.draftReviewDetail("notes", "notes-folder-draft");
            assertTrue(detail.contains("Trips"));
            assertTrue(detail.contains("won’t create a folder"));
            var folderChoices = new ArrayList<Boolean>();
            turn.review(fill.draftReviewTitle(), detail, fill, folderChoices::add);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(reviewButton(messages, "Approve").performClick());
            assertFalse(turn.consumeActionReview(AlphaNativeScreen.Operation.parse(input.put("value", "Other"))));
            assertFalse(turn.consumeActionReview(AlphaNativeScreen.Operation.parse(input.put("value", "Trips")
                .put("lease", "00000000-0000-4000-8000-000000000002"))));
            assertFalse(turn.consumeActionReview(cancel));
            assertTrue(turn.consumeActionReview(fill));
            assertFalse(turn.consumeActionReview(fill));
            var discard = cancel.draftReviewDetail("notes", "notes-folder-draft");
            assertTrue(discard.contains("discards the unsaved name"));
            turn.review(cancel.draftReviewTitle(), discard, cancel, folderChoices::add);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(reviewButton(messages, "Decline").performClick());
            assertFalse(turn.consumeActionReview(cancel));
            assertEquals(List.of(true, false), folderChoices);

            turn.review("Press Done?", "Synthetic", null, screenChoices::add);
            shadowOf(Looper.getMainLooper()).idle();
            overlay.setSeeScreenEnabledForTest(false);
            turn.review("Press Done?", "Synthetic", null, screenChoices::add);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(java.util.Arrays.asList(true, false, null, null), screenChoices);
        }
    }

    // spec/app/assistant/dock.md, "Story: Type without losing the composer"
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test public void landscapeEditorsStayInlineAndReapplyTextSizeWithoutReplacingTheDraft() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host = activity.get();
            var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host));
            View root = callInstanceMethod(overlay, "buildRootHierarchy", from(Context.class, host));
            host.setContentView(root);
            setField(overlay, "rootView", root);
            callInstanceMethod(overlay, "setMode", from(AlphaFloatingOverlayController.Mode.class, AlphaFloatingOverlayController.Mode.SHEET));
            EditText composer = root.findViewById(R.id.alpha_overlay_input);
            EditText search = root.findViewById(R.id.alpha_overlay_search_input);
            int inline = EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_EXTRACT_UI;
            assertEquals(inline | EditorInfo.IME_ACTION_SEND, composer.getImeOptions() & (inline | EditorInfo.IME_MASK_ACTION));
            assertEquals(inline | EditorInfo.IME_ACTION_SEARCH, search.getImeOptions() & (inline | EditorInfo.IME_MASK_ACTION));
            String question = "Which panel is open and which fields are on it";
            composer.setText(question);
            composer.setSelection(1, 4);
            float original = composer.getTextSize();
            float searchSize = search.getTextSize();
            composer.setTextSize(8f);
            search.setTextSize(8f);
            callInstanceMethod(overlay, "onDisplayConfigurationChanged");
            assertEquals(original, composer.getTextSize(), 0.01f);
            assertEquals(searchSize, search.getTextSize(), 0.01f);
            assertSame(composer, root.findViewById(R.id.alpha_overlay_input));
            assertEquals(question, composer.getText().toString());
            int width = Math.round(composer.getPaint().measureText(question) * 0.75f);
            composer.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            assertTrue(composer.getLineCount() > 1);
            assertEquals(1, composer.getSelectionStart());
            assertEquals(4, composer.getSelectionEnd());
        }
    }

    // spec/app/assistant/dock.md, "Story: Type without losing the composer"
    @Test public void shortKeyboardFramePreservesHeaderSpaceAndGivesSearchOneEditingRow() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host = activity.get();
            var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host));
            View root = callInstanceMethod(overlay, "buildRootHierarchy", from(Context.class, host));
            host.setContentView(root);
            setField(overlay, "rootView", root);
            callInstanceMethod(overlay, "setMode", from(AlphaFloatingOverlayController.Mode.class, AlphaFloatingOverlayController.Mode.SHEET));
            float density = host.getResources().getDisplayMetrics().density;
            int height = Math.round(412 * density);
            int ime = Math.round(252 * density);
            int status = Math.round(52 * density);
            var bounds = from(AlphaOverlaySheetPhysics.SheetBounds.class, AlphaOverlaySheetPhysics.computeBounds(height, density));
            setField(overlay, "statusTopInsetPx", status);
            setField(overlay, "imeBottomInsetPx", ime);
            callInstanceMethod(overlay, "syncSheetFullContainerLayout", bounds);
            LinearLayout card = getField(overlay, "sheetCard");
            View header = getField(overlay, "sheetHeaderRow");
            View footer = getField(overlay, "sheetFooterContainer");
            View bar = getField(overlay, "composerBar");
            EditText composer = root.findViewById(R.id.alpha_overlay_input);
            assertEquals(1, composer.getMaxLines());
            card.measure(View.MeasureSpec.makeMeasureSpec(Math.round(900 * density), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            assertTrue(status + card.getPaddingTop() + header.getMeasuredHeight() + footer.getMeasuredHeight() <= height);
            assertTrue(footer.getPaddingBottom() >= ime);
            assertEquals(View.VISIBLE, bar.getVisibility());
            callInstanceMethod(overlay, "openSheetSearchBar");
            assertEquals(View.GONE, bar.getVisibility());
            callInstanceMethod(overlay, "closeSheetSearchBar", from(boolean.class, false));
            assertEquals(View.VISIBLE, bar.getVisibility());
            setField(overlay, "imeBottomInsetPx", 0);
            callInstanceMethod(overlay, "syncSheetFullContainerLayout", bounds);
            assertEquals(Math.round(8 * density), card.getPaddingTop());
            assertEquals(Math.round(56 * density), bar.getMinimumHeight());
            assertEquals(4, composer.getMaxLines());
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
            for (String command : List.of("Fill Message Alpha", "Fill Voice prompt", "Please fill Message Alpha", "please FILL Voice prompt",
                    "Please fill Search messages")) {
                int before = messages.getChildCount();
                composer.setText("  " + command + " in the Assistant app with private fixture ");
                assertTrue(send.performClick());
                assertEquals("", composer.getText().toString());
                assertEquals(before + 1, messages.getChildCount());
                assertEquals("Open the Assistant app and ask from there to fill its draft.",
                    messageText(messages.getChildAt(before)));
                assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
            }
            overlay.setCapturedScreenForTest(new AlphaOverlayChatClient.ScreenSnapshot(
                AlphaIpcContract.NATIVE_BROWSER_PACKAGE, "Browser", null, false, false, "", 1));
            for (String command : List.of("Fill Address with  orchid.invalid", "Please fill Find in page with key\nwords",
                    "Fill Search Google or type a URL with\tprivate", "Please fill Address with: private draft",
                    "Please fill the Address with: private draft", "Fill the Find in page with key\nwords",
                    "Please fill my Address with: private draft", "Fill this Find in page with key\nwords",
                    "Fill the Search Google or type a URL with\tprivate", "Please fill the Address\nwith private",
                    "Please fill the Address field with: private draft", "Fill this Find in page field with key\nwords",
                    "Fill my Search Google or type a URL field with\tprivate", "Fill the Address\tfield with private",
                    "Fill the Address\twith private", "Fill  Find in page with private",
                    "Could you fill the Address field with private", "Would you please fill Find in page with: private",
                    "Can you type private into Address", "Type private into Address and press Go",
                    "Type private into the “Address” field", "Enter private in \"Find in page\"",
                    "Can you fill the ‘Search Google or type a URL’ field with private",
                    "Enter private in the Find in page field", "Enter private in Address into Find in page",
                    "Please type private\ntext into Address", "Type private into the\tSearch Google or type a URL field",
                    "Type " + "a".repeat(4_001) + " into Address")) {
                int before = messages.getChildCount();
                composer.setText(command);
                assertTrue(send.performClick());
                assertEquals(command, composer.getText().toString());
                assertEquals(before + 1, messages.getChildCount());
                assertEquals("Ask for the Browser control on its own from an available page.", messageText(messages.getChildAt(before)));
                assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
            }
            try (AlphaOverlayChatClient client = getField(overlay, "chatClient")) {
                composer.setText("Press Add attachment on the Ask Alpha sheet");
                assertTrue(send.performClick());
                assertTrue(root.findViewById(R.id.alpha_overlay_attach_sheet).isShown());
                int before = messages.getChildCount();
                composer.setText("Press Search");
                assertTrue(send.performClick());
                assertFalse(overlay.isSheetSearchOpen());
                assertEquals("Press Search", messageText(messages.getChildAt(before)));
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

            String onSheet = " on the Ask Alpha sheet";
            String scoped = "Please fill Message Alpha" + onSheet + " with " + literal;
            Consumer<String> keepPrivate = request -> {
                int before = messages.getChildCount();
                composer.setText(request);
                assertTrue(send.performClick());
                assertEquals(request, composer.getText().toString());
                assertEquals(before, messages.getChildCount());
                assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
            };
            keepPrivate.accept("Please fill Message Alpha with: private draft");
            keepPrivate.accept("Please fill Message Alpha" + onSheet + " with: private draft");
            keepPrivate.accept("Could you please fill Message Alpha" + onSheet + " with: private draft");

            overlay.setSeeScreenEnabledForTest(false);
            String protectedCommand = "Fill Message Alpha with local fixture when hidden";
            keepPrivate.accept(protectedCommand);
            keepPrivate.accept(scoped);
            keepPrivate.accept("Would you fill Message Alpha" + onSheet + " with " + literal);
            keepPrivate.accept("Can you please, fill Message Alpha" + onSheet + " with " + literal);

            overlay.setSeeScreenEnabledForTest(true);
            setField(session, "coreAssistVisit", null);
            keepPrivate.accept("Fill Message Alpha with stale local fixture");
            keepPrivate.accept(scoped);

            View hide = getField(overlay, "hideSheetControl");
            assertTrue(hide.performClick());
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2));
            assertFalse(composer.isShown());
            overlay.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, null);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(composer.isAttachedToWindow() && composer.isShown());
            assertEquals(View.GONE, privacyBadge.getVisibility());
            composer.setText("");
            overlay.expandFromAssist(scoped, AlphaFloatingOverlayController.PillAction.SEND, null);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(scoped, composer.getText().toString());
            assertEquals(1, messages.getChildCount());
            assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));

            overlay.setSeeScreenEnabledForTest(true);
            composer.setText("");
            overlay.onVoiceTranscript(scoped);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(scoped, composer.getText().toString());
            assertEquals(1, messages.getChildCount());
            assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));

            String fallbackLiteral = "Local draft while the app screen is hidden";
            composer.setText("Could you please fill Message Alpha with " + fallbackLiteral);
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
                if (AlphaOverlayChatClientVoiceTest.answerDeviceDecoder(method, resolve)) return true;
                voiceCalls.add(method);
                switch (method) {
                    case "startRecording" -> {
                        if (permissionDenied.get()) reject.accept("permission-denied", "Microphone permission denied.");
                        else resolve.accept(new JSONObject(Map.of("recordingId", id, "status", "recording")));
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
                View finish = sheetVoiceBar.findViewById(R.id.alpha_overlay_voice_waveform);
                assertTrue(finish.isShown() && finish.isEnabled() && finish.isClickable());
                assertEquals("Finish speaking and send", finish.getContentDescription());
                assertNotNull(finish.getForeground());
                assertTrue(finish.performClick());
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals(1, recognized.size());
                assertFalse(finish.isEnabled());
                assertNull(finish.getForeground());
                int transcribing = voiceCalls.size();
                finish.performClick();
                assertEquals(transcribing, voiceCalls.size());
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
                View currentWave = getField(overlay, "sheetVoiceWaveform");
                assertTrue(currentWave.performClick());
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
                int beforeDiscard = voiceCalls.size();
                recognized.get(5).accept(new JSONObject(Map.of("text", dictation)));
                assertEquals(dictation, composer.getText().toString());
                assertEquals(List.of("discardRecording"), voiceCalls.subList(beforeDiscard, voiceCalls.size()));
                int afterRecognition = voiceCalls.size();
                assertEquals(8, messages.getChildCount());
                assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));

                Consumer<String> submit = request -> {
                    composer.setText(request);
                    assertTrue(send.performClick());
                    assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
                };
                String readSheet = "What controls are on the Ask Alpha sheet?";
                overlay.setSeeScreenEnabledForTest(false);
                submit.accept(readSheet);
                assertTrue(messageText(messages.getChildAt(messages.getChildCount() - 1)).contains("See screen is off."));
                overlay.setSeeScreenEnabledForTest(true);
                int beforeFill = messages.getChildCount();
                submit.accept(scoped);
                assertEquals(literal, composer.getText().toString());
                assertEquals(literal.length(), composer.getSelectionStart());
                assertEquals(beforeFill + 1, messages.getChildCount());
                assertEquals("Filled Message Alpha.", messageText(messages.getChildAt(beforeFill)));
                submit.accept(readSheet);
                String resting = messageText(messages.getChildAt(messages.getChildCount() - 1));
                assertFalse(resting.contains("New chat"));
                assertFalse(resting.contains("Start new chat"));
                assertFalse(resting.contains("Chat history"));
                assertTrue(resting.contains("Minimize chat"));
                assertTrue(resting.contains("Add attachment, Message Alpha, Talk."));
                assertFalse(resting.contains("Search chat"));
                assertFalse(resting.contains("Photos"));
                assertFalse(resting.contains("Take screenshot"));
                assertFalse(resting.contains("Typed draft"));
                assertFalse(resting.contains("Core fixture"));
                assertFalse(resting.contains("Send"));
                assertTrue(resting.contains("See screen is on."));
                submit.accept("Press Talk" + onSheet);
                submit.accept("Press Send" + onSheet);
                submit.accept("Please tap Talk" + onSheet);
                submit.accept("Click Send" + onSheet);
                assertEquals(afterRecognition, voiceCalls.size());

                View expand = root.findViewById(R.id.alpha_overlay_expand);
                String originalDetent = expand.getContentDescription().toString();
                submit.accept("Press " + originalDetent);
                assertFalse(originalDetent.contentEquals(expand.getContentDescription()));
                submit.accept("Press " + expand.getContentDescription());
                assertEquals(originalDetent, expand.getContentDescription().toString());

                View panel = root.findViewById(R.id.alpha_overlay_attach_sheet);
                submit.accept("Press Add attachment");
                assertTrue(panel.isShown());
                submit.accept(readSheet);
                String expanded = messageText(messages.getChildAt(messages.getChildCount() - 1));
                assertTrue(expanded.contains("Search chat"));
                assertTrue(expanded.contains("Close attachments"));
                assertFalse(expanded.contains("Add attachment"));
                assertTrue(expanded.contains("Photos, Camera, Files, Screen"));
                assertFalse(expanded.contains("Take screenshot"));
                assertFalse(expanded.contains("Let Alpha read the screen"));
                for (String ownerOnly : List.of("Photos", "Photo library", "Camera", "Take photo", "Files", "Screen", "Capture screenshot")) {
                    keepPrivate.accept("Press " + ownerOnly + onSheet);
                    assertTrue(panel.isShown());
                }
                assertEquals(0, overlay.pendingAttachmentCount());
                submit.accept("Press Close attachments" + onSheet);
                assertFalse(panel.isShown());
                submit.accept("Please tap Add attachment" + onSheet);
                assertTrue(panel.isShown());
                submit.accept("Click Close attachments" + onSheet);
                assertFalse(panel.isShown());
                keepPrivate.accept("Press Search" + onSheet);
                keepPrivate.accept("Press New chat" + onSheet);

                submit.accept("Press Add attachment");
                submit.accept("Press Search chat");
                assertTrue(overlay.isSheetSearchOpen());
                assertFalse(panel.isShown());
                EditText search = root.findViewById(R.id.alpha_overlay_search_input);
                submit.accept("Fill Search messages" + onSheet + " with Message Alpha");
                assertEquals("Message Alpha", search.getText().toString());
                assertEquals("", composer.getText().toString());
                assertTrue(overlay.sheetSearchMatchCount() > 1);
                int firstMatch = overlay.sheetSearchCurrentIndex();
                submit.accept("Press Next match");
                assertTrue(firstMatch != overlay.sheetSearchCurrentIndex());
                submit.accept("Press Previous match");
                assertEquals(firstMatch, overlay.sheetSearchCurrentIndex());
                submit.accept("Press Next match in the Assistant app");
                assertEquals(firstMatch, overlay.sheetSearchCurrentIndex());
                assertEquals("Message Alpha", search.getText().toString());
                submit.accept("Press Close search" + onSheet);
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1));
                assertFalse(overlay.isSheetSearchOpen());
                assertEquals("", search.getText().toString());

                submit.accept("Press Add attachment");
                var review = new AtomicReference<Boolean>();
                overlay.onProposalReview("Keep this review?", "Synthetic", "Approve", "Decline", review::set);
                shadowOf(Looper.getMainLooper()).idle();
                keepPrivate.accept("Press Search" + onSheet);
                assertTrue(panel.isShown());
                assertNull(review.get());
                assertTrue(reviewButton(messages, "Decline").performClick());
                assertEquals(Boolean.FALSE, review.get());
                submit.accept("Press Search" + onSheet);
                assertTrue(overlay.isSheetSearchOpen());
                assertTrue(search.hasFocus());
                assertFalse(panel.isShown());
                submit.accept("Press Chat history" + onSheet);
                View history = getField(overlay, "sheetHistoryPanel");
                assertTrue(history.isShown());
                submit.accept(readSheet);
                assertTrue(messageText(messages.getChildAt(messages.getChildCount() - 1)).contains("Close chat history"));
                submit.accept("Press Close chat history");
                assertFalse(history.isShown());
                submit.accept("Press Add attachment");
                submit.accept("Press Search chat");
                submit.accept("Press Chat history" + onSheet);
                assertTrue(history.isShown());

                List<AlphaOverlayAttachments.AttachmentItem> staged = getField(overlay, "pendingAttachments");
                var attachment = new AlphaOverlayAttachments.AttachmentItem("fixture", "fixture.txt", "text/plain", "eA==", false);
                staged.add(attachment);
                int beforeNew = messages.getChildCount();
                keepPrivate.accept("Press New chat" + onSheet);
                submit.accept("Press Start new chat" + onSheet);
                submit.accept("Fill Message Alpha with draft alongside attachment");
                keepPrivate.accept(scoped);
                submit.accept(dictation);
                assertEquals(List.of(attachment), staged);
                assertEquals(beforeNew, messages.getChildCount());
                assertEquals(afterRecognition, voiceCalls.size());
                staged.clear();

                var ownerEdit = new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
                    @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
                    @Override public void afterTextChanged(Editable text) {
                        if (text.length() == 0) composer.setText("Newer edit");
                    }
                };
                composer.addTextChangedListener(ownerEdit);
                submit.accept("Press New chat" + onSheet);
                assertEquals("Newer edit", composer.getText().toString());
                assertTrue(history.isShown());
                submit.accept("Press Start new chat" + onSheet);
                composer.removeTextChangedListener(ownerEdit);
                assertEquals("Newer edit", composer.getText().toString());
                assertEquals(beforeNew, messages.getChildCount());
                submit.accept("Press Start new chat" + onSheet);
                assertEquals(0, messages.getChildCount());
                assertEquals("", composer.getText().toString());

                submit.accept("Press Add attachment");
                submit.accept("Press Search chat" + onSheet);
                submit.accept("Press Chat history" + onSheet);
                submit.accept(readSheet);
                assertTrue(messages.getChildCount() > 0);
                submit.accept("Press New chat" + onSheet);
                assertFalse(history.isShown());
                assertEquals(0, messages.getChildCount());
                assertEquals("", composer.getText().toString());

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

    private static View reviewButton(LinearLayout messages, String label) {
        var matches = new ArrayList<View>();
        messages.getChildAt(messages.getChildCount() - 1).findViewsWithText(matches, label, View.FIND_VIEWS_WITH_TEXT);
        return matches.stream().filter(view -> view instanceof android.widget.Button button && label.contentEquals(button.getText())).findFirst().orElseThrow();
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

    private static VoiceInteractionSession.AssistState fakeAssistState(
        VoiceInteractionSession.ActivityId activityId,
        ComponentName component,
        long startMs,
        long endMs,
        int count,
        boolean assistBlocked
    ) {
        AssistStructure.ViewNode root = callConstructor(AssistStructure.ViewNode.class);
        if (assistBlocked) {
            int blockedFlag = getStaticField(AssistStructure.ViewNode.class, "FLAGS_ASSIST_BLOCKED");
            setField(root, "mFlags", blockedFlag);
        }
        AssistStructure.WindowNode window = callConstructor(AssistStructure.WindowNode.class);
        setField(window, "mRoot", root);
        AssistStructure structure = new AssistStructure();
        setField(structure, "mActivityComponent", component);
        setField(structure, "mAcquisitionStartTime", startMs);
        setField(structure, "mAcquisitionEndTime", endMs);
        List<AssistStructure.WindowNode> windows = getField(structure, "mWindowNodes");
        windows.add(window);
        return callConstructor(
            VoiceInteractionSession.AssistState.class,
            from(VoiceInteractionSession.ActivityId.class, activityId),
            from(Bundle.class, new Bundle()),
            from(AssistStructure.class, structure),
            from(AssistContent.class, null),
            from(int.class, 0),
            from(int.class, count)
        );
    }

    @Test public void assistScreenshotCapturesWithoutAccessibilityAndFailsClosedOnProtectedOrBlockedTargets() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var host = Robolectric.buildActivity(Activity.class).setup().get();
        shadowOf(host.getApplication().getSystemService(android.os.UserManager.class)).setUserForeground(true);
        shadowOf(host.getApplication().getSystemService(android.os.UserManager.class)).setUserUnlocked(true);
        shadowOf(host.getApplication().getSystemService(android.os.PowerManager.class)).setIsInteractive(true);
        var lock = shadowOf(host.getApplication().getSystemService(android.app.KeyguardManager.class));
        lock.setKeyguardLocked(false);
        lock.setIsDeviceLocked(false);
        Settings.Secure.putInt(host.getContentResolver(), "assist_structure_enabled", 1);
        Settings.Secure.putInt(host.getContentResolver(), "assist_screenshot_enabled", 1);

        AlphaFloatingOverlayController previousShared = getStaticField(AlphaFloatingOverlayController.class, "instance");
        var overlay = new AlphaFloatingOverlayController(host, () -> null);
        setStaticField(AlphaFloatingOverlayController.class, "instance", overlay);
        var session = new AlphaVoiceInteractionSession(host, new AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool(host));
        var visit = session.new CoreAssistVisit();
        setField(session, "coreAssistVisit", visit);
        setField(overlay, "coreAssistVisit", visit);
        setField(overlay, "mode", AlphaFloatingOverlayController.Mode.SHEET);
        setField(overlay, "sheetPresentation", new Object());
        setField(overlay, "rootView", new View(host));
        overlay.setSeeScreenEnabledForTest(true);
        var notesComponent = new ComponentName("ai.alphacompute.native.notes", "ai.alphacompute.native.notes.NotesActivity");
        var initialId = activityId();
        try {
            assertNull(AlphaAccessibilityService.live());
            assertTrue(Boolean.TRUE.equals(callInstanceMethod(overlay, "canCaptureAssistScreenshotNow")));

            // Setting either assist_screenshot_enabled=0 or assist_structure_enabled=0 disables the Assist screenshot path.
            Settings.Secure.putInt(host.getContentResolver(), "assist_screenshot_enabled", 0);
            assertFalse(Boolean.TRUE.equals(callInstanceMethod(overlay, "canCaptureAssistScreenshotNow")));
            Settings.Secure.putInt(host.getContentResolver(), "assist_screenshot_enabled", 1);
            Settings.Secure.putInt(host.getContentResolver(), "assist_structure_enabled", 0);
            assertFalse(Boolean.TRUE.equals(callInstanceMethod(overlay, "canCaptureAssistScreenshotNow")));
            Settings.Secure.putInt(host.getContentResolver(), "assist_structure_enabled", 1);
            assertTrue(Boolean.TRUE.equals(callInstanceMethod(overlay, "canCaptureAssistScreenshotNow")));

            // Unrequested onHandleScreenshot outside explicit tap is ignored cleanly.
            Bitmap stray = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
            session.onHandleScreenshot(stray);
            stray.recycle();

            // Happy path: explicit capture -> SHOW_WITH_ASSIST | SHOW_WITH_SCREENSHOT -> verified assist + bitmap -> JPEG attachment.
            List<Integer> showFlagsSeen = new ArrayList<>();
            session.screenshotShowDispatchForTest = (args, flags) -> {
                showFlagsSeen.add(flags);
                session.onPrepareShow(args, flags);
                session.onShow(args, flags);
                long now = SystemClock.uptimeMillis();
                Bitmap sample = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888);
                sample.eraseColor(Color.BLUE);
                // Deliver screenshot before assist to verify arrival-order independence.
                session.onHandleScreenshot(sample);
                sample.recycle();
                session.onHandleAssist(fakeAssistState(initialId, notesComponent, now, now, 1, false));
            };
            AtomicReference<Bitmap> captured = new AtomicReference<>();
            visit.captureAssistScreenshot(() -> true, captured::set);
            assertEquals(1, showFlagsSeen.size());
            int expectedFlags = VoiceInteractionSession.SHOW_WITH_ASSIST | VoiceInteractionSession.SHOW_WITH_SCREENSHOT;
            assertEquals(expectedFlags, showFlagsSeen.get(0).intValue());
            Bitmap delivered = captured.get();
            assertNotNull(delivered);
            assertFalse(delivered.isRecycled());

            AlphaOverlayChatClient chatClient = getField(overlay, "chatClient");
            var encodedLatch = new java.util.concurrent.CountDownLatch(1);
            AtomicReference<AlphaOverlayAttachments.AttachmentItem> encodedItem = new AtomicReference<>();
            chatClient.encodeScreenshotBitmapAttachment(delivered, () -> true, item -> {
                encodedItem.set(item);
                encodedLatch.countDown();
            });
            assertTrue(encodedLatch.await(5, TimeUnit.SECONDS));
            assertNotNull(encodedItem.get());
            assertEquals("screenshot.jpg", encodedItem.get().name());
            assertEquals("image/jpeg", encodedItem.get().mimeType());
            assertTrue(encodedItem.get().isImage());
            assertTrue(delivered.isRecycled());

            // Fail-closed: FLAG_SECURE (null bitmap from Android) returns null.
            session.screenshotShowDispatchForTest = (args, flags) -> {
                session.onPrepareShow(args, flags);
                session.onShow(args, flags);
                long now = SystemClock.uptimeMillis();
                session.onHandleAssist(fakeAssistState(initialId, notesComponent, now, now, 1, false));
                session.onHandleScreenshot(null);
            };
            AtomicReference<Bitmap> secureResult = new AtomicReference<>(Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888));
            visit.captureAssistScreenshot(() -> true, secureResult::set);
            assertNull(secureResult.get());

            // Fail-closed: assist-blocked view hierarchy rejects even when bitmap arrived first.
            session.screenshotShowDispatchForTest = (args, flags) -> {
                session.onPrepareShow(args, flags);
                session.onShow(args, flags);
                long now = SystemClock.uptimeMillis();
                Bitmap sample = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
                session.onHandleScreenshot(sample);
                sample.recycle();
                session.onHandleAssist(fakeAssistState(initialId, notesComponent, now, now, 1, true));
            };
            AtomicReference<Bitmap> blockedHierarchyResult = new AtomicReference<>(Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888));
            visit.captureAssistScreenshot(() -> true, blockedHierarchyResult::set);
            assertNull(blockedHierarchyResult.get());

            // Fail-closed: blocked target (Wallet) rejects screenshot.
            var walletComponent = new ComponentName("ai.alphacompute.native.wallet", "ai.alphacompute.native.wallet.WalletActivity");
            session.screenshotShowDispatchForTest = (args, flags) -> {
                session.onPrepareShow(args, flags);
                session.onShow(args, flags);
                long now = SystemClock.uptimeMillis();
                Bitmap sample = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
                session.onHandleScreenshot(sample);
                sample.recycle();
                session.onHandleAssist(fakeAssistState(initialId, walletComponent, now, now, 1, false));
            };
            AtomicReference<Bitmap> walletResult = new AtomicReference<>(Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888));
            visit.captureAssistScreenshot(() -> true, walletResult::set);
            assertNull(walletResult.get());

            // Fail-closed: multi-window (count == 2) rejects screenshot.
            session.screenshotShowDispatchForTest = (args, flags) -> {
                session.onPrepareShow(args, flags);
                session.onShow(args, flags);
                long now = SystemClock.uptimeMillis();
                Bitmap sample = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
                session.onHandleScreenshot(sample);
                sample.recycle();
                session.onHandleAssist(fakeAssistState(initialId, notesComponent, now, now, 2, false));
            };
            AtomicReference<Bitmap> multiWindowResult = new AtomicReference<>(Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888));
            visit.captureAssistScreenshot(() -> true, multiWindowResult::set);
            assertNull(multiWindowResult.get());
        } finally {
            setStaticField(AlphaFloatingOverlayController.class, "instance", previousShared);
            AlphaOverlayChatClient chatClient = getField(overlay, "chatClient");
            if (chatClient != null) chatClient.close();
        }
    }

    @Config(sdk = 35)
    @Test public void d15ScreenAttachSucceedsWhenAndroid17StripsVisSelfTriggerFlags() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
        shadowOf(app.getSystemService(android.os.UserManager.class)).setUserUnlocked(true);
        shadowOf(app.getSystemService(android.os.PowerManager.class)).setIsInteractive(true);
        var lock = shadowOf(app.getSystemService(android.app.KeyguardManager.class));
        lock.setKeyguardLocked(false);
        lock.setIsDeviceLocked(false);
        Settings.Secure.putInt(app.getContentResolver(), "assist_structure_enabled", 1);
        Settings.Secure.putInt(app.getContentResolver(), "assist_screenshot_enabled", 1);
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);

        var owner = new ai.alphacompute.alphaphone.AlphaAgentService.Session(5, "owner");
        AlphaFloatingOverlayController previousShared = getStaticField(AlphaFloatingOverlayController.class, "instance");
        var overlay = new AlphaFloatingOverlayController(app, () -> owner);
        setStaticField(AlphaFloatingOverlayController.class, "instance", overlay);
        var handler = shadowOf(Looper.getMainLooper());
        var client = overlay.chatClientForTest();
        var role = new VoiceInteractionSession(app) {
            @Override public int getUserDisabledShowContext() { return 0; }
        };
        var session = new AlphaVoiceInteractionSession(app, new AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool(app));
        var screen = new AlphaNativeScreen(role, app, new android.os.Handler(Looper.getMainLooper()), unused -> {});
        setField(session, "nativeScreen", screen);
        var visibility = callConstructor(Class.forName(AlphaNativeScreen.class.getName() + "$Visibility")
            .asSubclass(VoiceInteractionSession.VisibleActivityCallback.class), from(AlphaNativeScreen.class, screen));
        setField(screen, "visibility", visibility);
        var clockVisible = visibleActivity();
        var clockId = clockVisible.getActivityId();
        var clockComponent = new ComponentName("ai.alphacompute.native.clock", "ai.alphacompute.nativeapp.clock.ClockActivity");
        var visit = session.new CoreAssistVisit();
        setField(session, "coreAssistVisit", visit);
        var visSelfTriggerShows = new java.util.concurrent.atomic.AtomicInteger();
        // Simulate Android 17 VoiceInteractionManagerService.enforceSessionFlags stripping
        // SHOW_WITH_ASSIST | SHOW_WITH_SCREENSHOT to 0 ("VIS self trigger not allowed").
        session.screenshotShowDispatchForTest = (args, flags) -> {
            visSelfTriggerShows.incrementAndGet();
            session.onPrepareShow(args, 0);
            session.onShow(args, 0);
        };
        var bridgeCaptures = new java.util.concurrent.atomic.AtomicInteger();
        var captureStarted = new java.util.concurrent.CountDownLatch(1);
        var allowCaptureFinish = new java.util.concurrent.CountDownLatch(1);
        var blockFirstCapture = new AtomicBoolean(true);
        setField(client, "verifiedBridgeCapture", new AlphaOverlayChatClient.VerifiedBridgeCapture() {
            @Override public boolean isInstalled() { return true; }
            @Override public byte[] captureDisplay(int maxWidth, int jpegQuality) {
                bridgeCaptures.incrementAndGet();
                if (blockFirstCapture.compareAndSet(true, false)) {
                    captureStarted.countDown();
                    try {
                        allowCaptureFinish.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                }
                return new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2, (byte) 0xFF, (byte) 0xD9};
            }
        });
        try {
            assertNull(AlphaAccessibilityService.live());
            overlay.attachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            overlay.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, visit);
            handler.idleFor(java.time.Duration.ofMillis(32));
            overlay.setSeeScreenEnabledForTest(true);
            // Deliver Assist before onVisible to verify arrival-order independence too.
            long now = SystemClock.uptimeMillis();
            session.onHandleAssist(fakeAssistState(clockId, clockComponent, now, now, 1, false));
            assertFalse("Target must not be ready before VisibleActivityCallback confirms visibility", visit.canCaptureVerifiedScreen());
            visibility.onVisible(clockVisible);
            assertTrue(visit.canCaptureVerifiedScreen());

            EditText field = getField(overlay, "inputField");
            field.setText("QA draft clock test");
            View attach = getField(overlay, "attachButton");
            View screenTile = getField(overlay, "attachScreenshotTile");
            View send = getField(overlay, "sendButton");

            // D15: Tap + -> Screen. Overlay stays visible on API 34+, no VIS self-trigger.
            assertTrue(attach.performClick());
            handler.idleFor(java.time.Duration.ofMillis(300));
            assertTrue(screenTile.performClick());
            assertFalse("Overlay must stay visible on Android 14+", Boolean.TRUE.equals(getField(overlay, "pickerHidden")));
            assertFalse(Boolean.TRUE.equals(getField(overlay, "screenshotHidOverlay")));
            assertTrue(overlay.isRootVisible());
            assertTrue("Bridge capture should start asynchronously", captureStarted.await(5, TimeUnit.SECONDS));

            // D16: While capture is pending, Send is disabled and tapping it keeps the draft unsent.
            assertNotNull(getField(overlay, "screenshotRequest"));
            assertFalse("Send must be guarded while capture is pending", send.isEnabled());
            callInstanceMethod(overlay, "handleComposerActionClicked");
            assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
            assertEquals("QA draft clock test", field.getText().toString());

            allowCaptureFinish.countDown();
            ExecutorService worker = getField(client, "worker");
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            handler.idleFor(java.time.Duration.ofMillis(32));

            assertEquals("VIS self-trigger show() must not be needed", 0, visSelfTriggerShows.get());
            assertEquals(1, bridgeCaptures.get());
            assertEquals("D15 screenshot must attach despite Android 17 VIS self-trigger block", 1, overlay.pendingAttachmentCount());
            assertEquals("QA draft clock test", field.getText().toString());
            assertTrue(overlay.isRootVisible());
            assertTrue(send.isEnabled());

            // D17: Remove screenshot and attach again — draft survives, only one image pending.
            List<AlphaOverlayAttachments.AttachmentItem> pending = getField(overlay, "pendingAttachments");
            assertEquals(1, pending.size());
            assertEquals("screenshot.jpg", pending.get(0).name());
            assertEquals("image/jpeg", pending.get(0).mimeType());
            pending.clear();
            callInstanceMethod(overlay, "renderPendingAttachmentsStrip");
            assertEquals(0, overlay.pendingAttachmentCount());

            assertTrue(attach.performClick());
            handler.idleFor(java.time.Duration.ofMillis(300));
            assertTrue(screenTile.performClick());
            assertFalse(Boolean.TRUE.equals(getField(overlay, "pickerHidden")));
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            handler.idleFor(java.time.Duration.ofMillis(32));

            assertEquals(2, bridgeCaptures.get());
            assertEquals(0, visSelfTriggerShows.get());
            assertEquals(1, overlay.pendingAttachmentCount());
            assertEquals("QA draft clock test", field.getText().toString());
            assertTrue(overlay.isRootVisible());

            var receipts = new ArrayList<Integer>();
            Runnable attached = () -> receipts.add(overlay.pendingAttachmentCount());
            long taken = SystemClock.elapsedRealtime();
            assertFalse(Boolean.TRUE.equals(getField(overlay, "foregroundConfirmed")));
            assertNull(overlay.reserveSavedScreenshot(taken, "ai.alphacompute.native.phone", attached));
            assertEquals(1, overlay.pendingAttachmentCount());
            assertTrue(send.isEnabled());
            var fromClock = overlay.reserveSavedScreenshot(taken, clockComponent.getPackageName(), attached);
            assertNotNull(fromClock);
            assertFalse(send.isEnabled());
            fromClock.accept(new AlphaOverlayAttachments.AttachmentItem("clock", "Clock.png", "image/png", "AQ==", true));
            assertEquals(List.of(2), receipts);
            assertTrue(send.isEnabled());
            handler.idleFor(java.time.Duration.ofMillis(32));
            var leaving = overlay.reserveSavedScreenshot(SystemClock.elapsedRealtime(), clockComponent.getPackageName(), attached);
            assertNotNull(leaving);
            visibility.onInvisible(clockId);
            leaving.accept(new AlphaOverlayAttachments.AttachmentItem("late", "Late.png", "image/png", "Ag==", true));
            assertEquals(List.of(2), receipts);
            assertEquals(2, overlay.pendingAttachmentCount());
            assertEquals("QA draft clock test", field.getText().toString());
        } finally {
            allowCaptureFinish.countDown();
            setField(overlay, "coreAssistVisit", null);
            setField(session, "coreAssistVisit", null);
            setField(screen, "visibility", null);
            overlay.detachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);
            setStaticField(AlphaFloatingOverlayController.class, "instance", previousShared);
            client.close();
            ShadowChoreographer.reset();
        }
    }

    @Config(sdk = 35)
    @Test public void d18VerifiedBridgeCaptureFailsClosedOnProtectedScreensAndActivityOrConsentChanges() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
        var app = org.robolectric.RuntimeEnvironment.getApplication();
        shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
        shadowOf(app.getSystemService(android.os.UserManager.class)).setUserUnlocked(true);
        shadowOf(app.getSystemService(android.os.PowerManager.class)).setIsInteractive(true);
        var lock = shadowOf(app.getSystemService(android.app.KeyguardManager.class));
        lock.setKeyguardLocked(false);
        lock.setIsDeviceLocked(false);
        Settings.Secure.putInt(app.getContentResolver(), "assist_structure_enabled", 1);
        Settings.Secure.putInt(app.getContentResolver(), "assist_screenshot_enabled", 1);
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);

        var owner = new ai.alphacompute.alphaphone.AlphaAgentService.Session(5, "owner");
        var serving = new AtomicReference<>(owner);
        AlphaFloatingOverlayController previousShared = getStaticField(AlphaFloatingOverlayController.class, "instance");
        var overlay = new AlphaFloatingOverlayController(app, serving::get);
        setStaticField(AlphaFloatingOverlayController.class, "instance", overlay);
        var handler = shadowOf(Looper.getMainLooper());
        var client = overlay.chatClientForTest();
        ExecutorService worker = getField(client, "worker");
        var disabledShowContext = new java.util.concurrent.atomic.AtomicInteger(0);
        var role = new VoiceInteractionSession(app) {
            @Override public int getUserDisabledShowContext() { return disabledShowContext.get(); }
        };
        var session = new AlphaVoiceInteractionSession(app, new AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool(app));
        var screen = new AlphaNativeScreen(role, app, new android.os.Handler(Looper.getMainLooper()), unused -> {});
        setField(session, "nativeScreen", screen);
        var visSelfTriggerShows = new java.util.concurrent.atomic.AtomicInteger();
        session.screenshotShowDispatchForTest = (args, flags) -> {
            visSelfTriggerShows.incrementAndGet();
            session.onPrepareShow(args, 0);
            session.onShow(args, 0);
        };
        var notesComponent = new ComponentName("ai.alphacompute.native.notes", "ai.alphacompute.nativeapp.notes.NotesActivity");
        var walletComponent = new ComponentName("ai.alphacompute.native.wallet", "ai.alphacompute.nativeapp.wallet.WalletActivity");
        try {
            overlay.attachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));

            // Case 1: Blocked target (Wallet), assist-blocked hierarchy, or multi-window fails closed before bridge IPC.
            for (String blockedKind : List.of("wallet", "assist-blocked", "multi-window")) {
                overlay.setSeeScreenEnabledForTest(false);
                var visibility = callConstructor(Class.forName(AlphaNativeScreen.class.getName() + "$Visibility")
                    .asSubclass(VoiceInteractionSession.VisibleActivityCallback.class), from(AlphaNativeScreen.class, screen));
                setField(screen, "visibility", visibility);
                ((java.util.Set<?>) getField(screen, "visibleActivities")).clear();
                var targetVisible = visibleActivity();
                var visit = session.new CoreAssistVisit();
                setField(session, "coreAssistVisit", visit);
                overlay.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, visit);
                handler.idleFor(java.time.Duration.ofMillis(32));
                overlay.setSeeScreenEnabledForTest(true);
                var bridgeCalls = new java.util.concurrent.atomic.AtomicInteger();
                setField(client, "verifiedBridgeCapture", new AlphaOverlayChatClient.VerifiedBridgeCapture() {
                    @Override public boolean isInstalled() { return true; }
                    @Override public byte[] captureDisplay(int maxWidth, int jpegQuality) {
                        bridgeCalls.incrementAndGet();
                        return new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2, (byte) 0xFF, (byte) 0xD9};
                    }
                });
                visibility.onVisible(targetVisible);
                long now = SystemClock.uptimeMillis();
                ComponentName comp = "wallet".equals(blockedKind) ? walletComponent : notesComponent;
                int count = "multi-window".equals(blockedKind) ? 2 : 1;
                boolean assistBlocked = "assist-blocked".equals(blockedKind);
                session.onHandleAssist(fakeAssistState(targetVisible.getActivityId(), comp, now, now, count, assistBlocked));

                assertFalse(blockedKind, visit.canCaptureVerifiedScreen());
                EditText field = getField(overlay, "inputField");
                field.setText("keep protected draft");
                View attach = getField(overlay, "attachButton");
                View screenTile = getField(overlay, "attachScreenshotTile");
                assertTrue(attach.performClick());
                handler.idleFor(java.time.Duration.ofMillis(300));
                if ("multi-window".equals(blockedKind)) {
                    assertTrue(screenTile.performClick());
                    handler.idleFor(java.time.Duration.ofMillis(32));
                } else {
                    assertTrue(blockedKind, visit.isInitialScreenBlocked());
                    assertFalse(blockedKind, screenTile.isEnabled());
                }
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                handler.idleFor(java.time.Duration.ofMillis(32));
                assertEquals(blockedKind, 0, bridgeCalls.get());
                assertEquals(blockedKind, 0, visSelfTriggerShows.get());
                assertEquals(blockedKind, 0, overlay.pendingAttachmentCount());
                assertEquals(blockedKind, "keep protected draft", field.getText().toString());
                callInstanceMethod(overlay, "closeAttachMediaSheet");
                setField(overlay, "coreAssistVisit", null);
                setField(session, "coreAssistVisit", null);
                setField(screen, "visibility", null);
            }

            // Case 2: Mid-capture transitions & dynamic FLAG_SECURE fail closed and preserve draft.
            for (String scenario : List.of(
                "flag-secure-null",
                "switch-to-other",
                "switch-away-and-back",
                "see-screen-toggle",
                "owner-change",
                "disabled-show-context"
            )) {
                serving.set(owner);
                disabledShowContext.set(0);
                overlay.setSeeScreenEnabledForTest(false);
                var visibility = callConstructor(Class.forName(AlphaNativeScreen.class.getName() + "$Visibility")
                    .asSubclass(VoiceInteractionSession.VisibleActivityCallback.class), from(AlphaNativeScreen.class, screen));
                setField(screen, "visibility", visibility);
                ((java.util.Set<?>) getField(screen, "visibleActivities")).clear();
                var notesVisible = visibleActivity();
                var otherVisible = visibleActivity();
                var visit = session.new CoreAssistVisit();
                setField(session, "coreAssistVisit", visit);
                overlay.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, visit);
                handler.idleFor(java.time.Duration.ofMillis(32));
                overlay.setSeeScreenEnabledForTest(true);
                visibility.onVisible(notesVisible);
                long now = SystemClock.uptimeMillis();
                session.onHandleAssist(fakeAssistState(notesVisible.getActivityId(), notesComponent, now, now, 1, false));
                assertTrue(scenario, visit.canCaptureVerifiedScreen());

                var enteredCapture = new java.util.concurrent.CountDownLatch(1);
                var releaseCapture = new java.util.concurrent.CountDownLatch(1);
                setField(client, "verifiedBridgeCapture", new AlphaOverlayChatClient.VerifiedBridgeCapture() {
                    @Override public boolean isInstalled() { return true; }
                    @Override public byte[] captureDisplay(int maxWidth, int jpegQuality) {
                        enteredCapture.countDown();
                        try {
                            releaseCapture.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            return null;
                        }
                        if ("flag-secure-null".equals(scenario)) return null;
                        return new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2, (byte) 0xFF, (byte) 0xD9};
                    }
                });

                EditText field = getField(overlay, "inputField");
                field.setText("original draft " + scenario);
                View attach = getField(overlay, "attachButton");
                View screenTile = getField(overlay, "attachScreenshotTile");
                assertTrue(attach.performClick());
                handler.idleFor(java.time.Duration.ofMillis(300));
                assertTrue(screenTile.performClick());
                assertTrue(scenario, enteredCapture.await(5, TimeUnit.SECONDS));

                switch (scenario) {
                    case "switch-to-other" -> visibility.onVisible(otherVisible);
                    case "switch-away-and-back" -> {
                        visibility.onInvisible(notesVisible.getActivityId());
                        visibility.onVisible(notesVisible);
                    }
                    case "see-screen-toggle" -> {
                        overlay.setSeeScreenEnabledForTest(false);
                        overlay.setSeeScreenEnabledForTest(true);
                    }
                    case "owner-change" -> serving.set(new ai.alphacompute.alphaphone.AlphaAgentService.Session(5, "other"));
                    case "disabled-show-context" -> disabledShowContext.set(VoiceInteractionSession.SHOW_WITH_SCREENSHOT);
                    default -> {}
                }

                releaseCapture.countDown();
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                handler.idleFor(java.time.Duration.ofMillis(32));

                assertEquals(scenario, 0, overlay.pendingAttachmentCount());
                assertEquals(scenario, 0, visSelfTriggerShows.get());
                assertNull(scenario, getField(overlay, "screenshotRequest"));
                assertEquals(scenario, "original draft " + scenario, field.getText().toString());
                assertTrue(scenario, overlay.isRootVisible());
                if ("switch-away-and-back".equals(scenario)) {
                    assertFalse("Switching away and back must permanently retire capture target", visit.canCaptureVerifiedScreen());
                }
                setField(overlay, "coreAssistVisit", null);
                setField(session, "coreAssistVisit", null);
                setField(screen, "visibility", null);
            }
        } finally {
            setField(overlay, "coreAssistVisit", null);
            setField(session, "coreAssistVisit", null);
            setField(screen, "visibility", null);
            overlay.detachFallbackService(app);
            handler.idleFor(java.time.Duration.ofMillis(32));
            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);
            setStaticField(AlphaFloatingOverlayController.class, "instance", previousShared);
            client.close();
            ShadowChoreographer.reset();
        }
    }
}

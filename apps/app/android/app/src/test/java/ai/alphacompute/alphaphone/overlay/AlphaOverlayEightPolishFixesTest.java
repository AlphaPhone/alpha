package ai.alphacompute.alphaphone.overlay;

import android.app.Application;
import android.content.Intent;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSettings;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.util.ReflectionHelpers.setField;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AlphaOverlayEightPolishFixesTest {
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
    }

    private static void settleMainLooper() {
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(120));
        ShadowLooper.shadowMainLooper().runToEndOfTasks();
    }

    private static void focusExpandedSheet(AlphaFloatingOverlayController controller) {
        // Robolectric does not focus overlay windows. Deliver Android's initial focus
        // before draining the queue past the deadline for an invisible sheet.
        for (int frame = 0; frame < 60; frame++) {
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
            var pending = controller.debugSheetWindowRoot();
            if (pending != null && pending.isAttachedToWindow()) break;
        }
        assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
        var sheet = controller.debugSheetWindowRoot();
        assertNotNull(sheet);
        assertTrue(sheet.isAttachedToWindow());
        Object root = org.robolectric.util.ReflectionHelpers.callInstanceMethod(sheet, "getViewRootImpl");
        org.robolectric.shadows.ShadowViewRootImpl window = org.robolectric.shadow.api.Shadow.extract(root);
        window.callWindowFocusChanged(true);
        settleMainLooper();
        assertTrue(sheet.hasWindowFocus());
    }

    private void runWithExpandedSheet(Consumer<AlphaFloatingOverlayController> scenario) {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            settleMainLooper();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            settleMainLooper();
            controller.expandFromAssist("launcher", "", false);
            focusExpandedSheet(controller);
            scenario.accept(controller);
        } finally {
            controller.setImeBottomInsetForTest(0);
            controller.setCapturedScreenForTest(null);
            controller.onAssistantDone("", false);
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            settleMainLooper();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    private static View findDescendant(View root, String contentDescription, String textNeedle) {
        if (root == null) return null;
        if (contentDescription != null) {
            CharSequence cd = root.getContentDescription();
            if (cd != null && contentDescription.contentEquals(cd)) return root;
        }
        if (textNeedle != null && root instanceof TextView tv) {
            CharSequence txt = tv.getText();
            if (txt != null && txt.toString().contains(textNeedle)) return tv;
        }
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View hit = findDescendant(group.getChildAt(i), contentDescription, textNeedle);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    @Test
    public void halfSheetStaysOpenAcrossRecentsAndNonBrowserViewOpensWhileFullAndBrowserCollapse() {
        runWithExpandedSheet(controller -> {
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            assertEquals(AlphaOverlaySheetPhysics.SheetDetent.HALF, controller.currentSheetDetent());

            controller.onForegroundWindowChanged("com.android.systemui", "Recents", false, false);
            settleMainLooper();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            assertTrue(controller.isSystemOverlayHidden());

            controller.onForegroundWindowChanged("ai.alphacompute.native.notes", "Notes", false, false);
            settleMainLooper();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            assertFalse(controller.isSystemOverlayHidden());

            controller.collapseToPillForViewOpen(false);
            settleMainLooper();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());

            controller.collapseToPillForViewOpen(true);
            settleMainLooper();
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());

            controller.expandFromAssist("launcher", "", false);
            focusExpandedSheet(controller);
            View expandBtn = controller.debugRootView().findViewById(R.id.alpha_overlay_expand);
            assertNotNull(expandBtn);
            expandBtn.performClick();
            settleMainLooper();
            assertEquals(AlphaOverlaySheetPhysics.SheetDetent.FULL, controller.currentSheetDetent());

            controller.collapseToPillForViewOpen(false);
            settleMainLooper();
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());

            controller.expandFromAssist("launcher", "", false);
            focusExpandedSheet(controller);
            expandBtn.performClick();
            settleMainLooper();
            controller.onForegroundWindowChanged("com.android.systemui", "Recents", false, false);
            settleMainLooper();
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
        });
    }

    @Test
    public void singleMonochromeShimmerProgressRowMutatesInPlaceWithoutStackedRows() {
        runWithExpandedSheet(controller -> {
            controller.beginAssistantTurnForTest();
            assertEquals("Thinking", controller.activeAssistantBubbleTextForTest());
            assertTrue(controller.isActiveAssistantShimmerActive());
            assertEquals(0, controller.activeAssistantProgressRowCountForTest());

            controller.onAssistantProgress(
                "",
                List.of(
                    new AlphaOverlayChatClient.StepSummary("Checking notes", "done"),
                    new AlphaOverlayChatClient.StepSummary("Updating draft", "running")
                )
            );
            settleMainLooper();
            assertEquals("Updating draft", controller.activeAssistantBubbleTextForTest());
            assertTrue(controller.isActiveAssistantShimmerActive());
            assertEquals(0, controller.activeAssistantProgressRowCountForTest());

            controller.onAssistantDelta("Draft updated.");
            settleMainLooper();
            assertEquals("Draft updated.", controller.activeAssistantBubbleTextForTest());
            assertFalse(controller.isActiveAssistantShimmerActive());
            assertEquals(0, controller.activeAssistantProgressRowCountForTest());
        });
    }

    // spec/app/assistant/dock.md, "Story: Keep the app's screen while Ask Alpha rests"; spec/app/assistant/attachments.md, "Story: Choose files to attach"; spec/app/assistant/search.md, "Story: Search my conversations"
    @Test
    public void attachButtonRotatesSmoothlyBetweenPlusAndCloseOnToggleAndCollapse() {
        runWithExpandedSheet(controller -> {
            View root = controller.debugRootView();
            View attachBtn = root.findViewById(R.id.alpha_overlay_attach);
            View attachSheet = root.findViewById(R.id.alpha_overlay_attach_sheet);
            assertNotNull(attachBtn);
            assertNotNull(attachSheet);
            assertEquals(0f, attachBtn.getRotation(), 0.01f);
            assertEquals("Add attachment", attachBtn.getContentDescription());

            attachBtn.performClick();
            settleMainLooper();
            assertEquals(View.VISIBLE, attachSheet.getVisibility());
            assertEquals(45f, attachBtn.getRotation(), 0.01f);
            assertEquals("Close attachments", attachBtn.getContentDescription());

            attachBtn.performClick();
            settleMainLooper();
            assertEquals(View.GONE, attachSheet.getVisibility());
            assertEquals(0f, attachBtn.getRotation(), 0.01f);
            assertEquals("Add attachment", attachBtn.getContentDescription());

            attachBtn.performClick();
            settleMainLooper();
            assertEquals(45f, attachBtn.getRotation(), 0.01f);

            EditText draft = root.findViewById(R.id.alpha_overlay_input);
            draft.setText("Keep this draft");
            controller.collapseToPill();
            settleMainLooper();
            assertEquals(0f, attachBtn.getRotation(), 0.01f);
            assertEquals("Add attachment", attachBtn.getContentDescription());

            View actions = findDescendant(controller.debugDockView(), "Chat actions", null);
            assertTrue(actions.isShown());
            assertTrue(actions.performClick());
            settleMainLooper();
            View sheet = controller.debugRootView();
            EditText resumed = sheet.findViewById(R.id.alpha_overlay_input);
            assertEquals("Keep this draft", resumed.getText().toString());
            assertFalse(resumed.isFocused());
            assertTrue(findDescendant(sheet, "Files", null).isShown());
            assertTrue(findDescendant(sheet, "Search chat", null).performClick());
            settleMainLooper();
            assertTrue(sheet.findViewById(R.id.alpha_overlay_search_input).isFocused());
            assertFalse(sheet.findViewById(R.id.alpha_overlay_attach_sheet).isShown());
            assertEquals("Keep this draft", resumed.getText().toString());
        });
    }

    private static View mountSheet(android.app.Activity host, AlphaFloatingOverlayController controller) {
        setField(controller, "keyguardHidden", false);
        View root = org.robolectric.util.ReflectionHelpers.callInstanceMethod(controller, "buildSheetView",
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(android.content.Context.class, host));
        setField(controller, "sheetScrim", root);
        setField(controller, "rootView", root);
        setField(controller, "sheetPresentation", new Object());
        setField(controller, "mode", AlphaFloatingOverlayController.Mode.SHEET);
        host.setContentView(root);
        return root;
    }

    @Test
    public void windowScreenshotKeepsTheVisibleDraftAndDoesNotSend() {
        try (var activity = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup()) {
            var host = activity.get();
            Shadows.shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
            var owner = new AlphaAgentService.Session(5, "owner");
            var serving = new AtomicReference<AlphaAgentService.Session>();
            var controller = new AlphaFloatingOverlayController(host, serving::get);
            View root = mountSheet(host, controller);
            activity.visible();
            var editor = (android.widget.EditText) root.findViewById(R.id.alpha_overlay_input);
            var source = new ai.alphacompute.control.AlphaAccessibilityService.CapturedObservation(
                1, "ai.alphacompute.native.notes", "", null,
                ai.alphacompute.control.AlphaControlPolicy.ScreenProtection.ScreenClear, 1, 31, List.of());
            var screen = AlphaOverlayChatClient.snapshotFromUnpreparedObservation(source, "Notes", true, "");
            var waiting = new Semaphore(0);
            var release = new Semaphore(0);
            var original = controller.chatClientForTest();
            try (var capture = new AlphaOverlayChatClient(app, controller, null, () -> source, (pkg, id) -> {
                if (!source.packageName.equals(pkg) || id != source.primaryWindowId) return null;
                waiting.release();
                try {
                    if (!release.tryAcquire(5, TimeUnit.SECONDS)) return null;
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return null;
                }
                return new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2, (byte) 0xFF, (byte) 0xD9};
            })) {
                setField(controller, "chatClient", capture);
                controller.setSeeScreenEnabledForTest(true);
                controller.setCapturedScreenForTest(screen);
                View send = root.findViewById(R.id.alpha_overlay_send);
                ViewGroup tray = org.robolectric.util.ReflectionHelpers.getField(controller, "attachMediaSheet");
                var option = new android.widget.Button(host);
                var consent = new android.widget.Button(host);
                tray.addView(option);
                tray.addView(consent);
                setField(controller, "screenshotChoice", option);
                setField(controller, "screenContextButton", consent);
                java.util.function.Supplier<AlphaScreenContextActivity.Access> access =
                    () -> AlphaScreenContextActivity.Access.REQUESTABLE;
                Runnable take = () -> {
                    root.findViewById(R.id.alpha_overlay_attach).performClick();
                    settleMainLooper();
                    View tile = findDescendant(root, "Capture screenshot", null);
                    assertTrue(tile.isShown());
                    org.robolectric.util.ReflectionHelpers.callInstanceMethod(controller, "bindScreenTile",
                        org.robolectric.util.ReflectionHelpers.ClassParameter.from(java.util.function.Supplier.class, access));
                    assertTrue(tile.performClick());
                    assertFalse(option.isShown());
                    assertFalse(consent.isShown());
                    assertFalse(tray.isShown());
                    assertTrue(Shadows.shadowOf(host).getNextStartedActivity() == null);
                };
                if (BuildConfig.ALPHA_CORE_HEADLESS) {
                    take.run();
                    assertTrue(send.isEnabled());
                    assertEquals(0, controller.pendingAttachmentCount());
                }
                serving.set(owner);
                editor.setText("Keep my question");
                take.run();
                assertTrue("No capture requested", waiting.tryAcquire(4, TimeUnit.SECONDS));
                assertTrue("Sheet disappeared during capture", editor.isShown());
                assertFalse(send.isEnabled());
                editor.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
                assertEquals("Keep my question", editor.getText().toString());
                assertEquals(0, controller.pendingAttachmentCount());
                assertFalse(controller.isTurnInFlight());
                releaseScreenshot(release, send);
                assertEquals(1, controller.pendingAttachmentCount());
                assertTrue(send.isEnabled());
                assertTrue(editor.isShown());
                assertEquals("Keep my question", editor.getText().toString());
                assertFalse(controller.isTurnInFlight());
                assertTrue(findDescendant(root, "Remove screenshot.jpg", null).performClick());
                assertEquals(0, controller.pendingAttachmentCount());
                assertEquals("Keep my question", editor.getText().toString());
                for (Runnable retire : List.<Runnable>of(
                    () -> serving.set(new AlphaAgentService.Session(5, "other")),
                    () -> serving.set(new AlphaAgentService.Session(6, "owner")),
                    () -> capture.adoptConversation("another-thread"),
                    () -> controller.setSeeScreenEnabledForTest(false)
                )) {
                    serving.set(owner);
                    take.run();
                    assertTrue(waiting.tryAcquire(4, TimeUnit.SECONDS));
                    retire.run();
                    releaseScreenshot(release, send);
                    assertEquals(0, controller.pendingAttachmentCount());
                    assertEquals("Keep my question", editor.getText().toString());
                    assertFalse(controller.isTurnInFlight());
                }
            } catch (InterruptedException interrupted) {
                throw new AssertionError(interrupted);
            } finally {
                release.release();
                setField(controller, "chatClient", original);
                editor.setText("");
                original.close();
            }
        }
    }

    private static void releaseScreenshot(Semaphore release, View send) throws InterruptedException {
        assertFalse(send.isEnabled());
        release.release();
        for (int i = 0; i < 100 && !send.isEnabled(); i++) {
            Thread.sleep(10);
            ShadowLooper.shadowMainLooper().idle();
        }
        assertTrue(send.isEnabled());
    }

    @Test
    public void screenshotTileNeedsAnObservedWindowAndSurfacesSettingsNoticeWhenUnavailable() {
        Shadows.shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
        try (var activity = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup()) {
            var owner = new AlphaAgentService.Session(5, "owner");
            var controller = new AlphaFloatingOverlayController(activity.get(), () -> owner);
            View root = mountSheet(activity.get(), controller);
            activity.visible();
            View attachBtn = root.findViewById(R.id.alpha_overlay_attach);
            View attachSheet = root.findViewById(R.id.alpha_overlay_attach_sheet);
            View messagesList = ((ViewGroup) root.findViewById(R.id.alpha_overlay_messages)).getChildAt(0);
            controller.setSeeScreenEnabledForTest(true);
            controller.setCapturedScreenForTest(null);
            assertTrue("Attach button hidden", attachBtn.isShown());
            assertTrue(attachBtn.performClick());
            assertTrue("Tray hidden", attachSheet.isShown());

            View screenshotTile = findDescendant(attachSheet, "Capture screenshot", null);
            assertNotNull(screenshotTile);
            controller.setCapturedScreenForTest(new AlphaOverlayChatClient.ScreenSnapshot(
                "ai.alphacompute.native.browser",
                "Browser",
                null,
                true,
                false,
                "Private",
                1
            ));
            assertFalse(screenshotTile.isEnabled());
            assertTrue(screenshotTile.getAlpha() < 0.6f);
            controller.setCapturedScreenForTest(null);
            assertTrue(screenshotTile.isEnabled());
            assertTrue(screenshotTile.getAlpha() < 1f);
            assertTrue(screenshotTile.getAlpha() > 0.7f);

            assertTrue("Screenshot tile hidden", screenshotTile.isShown());
            assertTrue("Overlay hidden", controller.isRootVisible());
            assertTrue("Screen action not bound", screenshotTile.performClick());
            assertEquals(View.GONE, attachSheet.getVisibility());
            View openSettingsPill = findDescendant(messagesList, null, "Open Settings");
            assertNotNull(openSettingsPill);
            openSettingsPill.performClick();
            settleMainLooper();
            Intent started = Shadows.shadowOf(app).getNextStartedActivity();
            assertNotNull(started);
            assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, started.getAction());

            controller.chatClientForTest().close();
        }
    }

    // spec/app/assistant/chats.md, "Story: Start a conversation, or fork one"
    @Test
    public void attachTraySearchKeepsHistoryAndNewChatOutOfTheHeader() {
        runWithExpandedSheet(controller -> {
            View root = controller.debugRootView();
            View attachBtn = root.findViewById(R.id.alpha_overlay_attach);
            ViewGroup attachSheet = root.findViewById(R.id.alpha_overlay_attach_sheet);
            assertNotNull(attachBtn);
            assertNotNull(attachSheet);

            attachBtn.performClick();
            settleMainLooper();
            assertEquals(View.VISIBLE, attachSheet.getVisibility());
            assertEquals(1, attachSheet.getChildCount());
            assertNotNull(findDescendant(attachSheet, "Photo library", null));
            assertNotNull(findDescendant(attachSheet, "Take photo", null));
            assertNotNull(findDescendant(attachSheet, "Files", null));
            assertNotNull(findDescendant(attachSheet, "Capture screenshot", null));
            assertNotNull(findDescendant(attachSheet, "Search chat", null));
            org.junit.Assert.assertNull(findDescendant(attachSheet, "New chat", null));
            org.junit.Assert.assertNull(findDescendant(attachSheet, "Chat history", null));

            View newChatBtn = root.findViewById(R.id.alpha_overlay_new_chat);
            View historyBtn = root.findViewById(R.id.alpha_overlay_history);
            View expandBtn = root.findViewById(R.id.alpha_overlay_expand);
            View minimizeBtn = root.findViewById(R.id.alpha_overlay_minimize);
            assertNotNull(newChatBtn);
            assertNotNull(historyBtn);
            assertNotNull(expandBtn);
            assertNotNull(minimizeBtn);
            assertEquals(expandBtn.getParent(), minimizeBtn.getParent());
            assertFalse(expandBtn.getParent() == newChatBtn.getParent());
            assertFalse(expandBtn.getParent() == historyBtn.getParent());
            assertFalse(newChatBtn.isShown());
            assertFalse(historyBtn.isShown());
            findDescendant(attachSheet, "Search chat", null).performClick();
            settleMainLooper();
            View search = root.findViewById(R.id.alpha_overlay_search_input);
            assertTrue(search.isFocused());
            assertTrue(historyBtn.isShown());
            assertEquals("Chat history", String.valueOf(historyBtn.getContentDescription()));
            historyBtn.performClick();
            settleMainLooper();
            assertTrue(newChatBtn.isShown());
            assertEquals("Start new chat", String.valueOf(newChatBtn.getContentDescription()));
            assertFalse(controller.isSheetSearchOpen());
            assertEquals(View.GONE, attachSheet.getVisibility());
            assertTrue(newChatBtn.performClick());
            settleMainLooper();
            EditText composer = root.findViewById(R.id.alpha_overlay_input);
            assertFalse(newChatBtn.isShown());
            assertFalse(search.isFocused());
            controller.onOverlayEnvironmentChanged(false, true, false);
            controller.setImeBottomInsetForTest(root.getHeight() / 3);
            settleMainLooper();
            assertTrue(composer.getHeight() > 0);
            for (int key : new int[]{KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_B}) {
                root.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, key));
                root.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, key));
                settleMainLooper();
                assertEquals("Key " + key + " dismissed the sheet", AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            }
            assertTrue("a b".equalsIgnoreCase(composer.getText().toString()));
            assertTrue("New chat must focus its visible composer", composer.isFocused());
            assertEquals(composer, root.findFocus());
            var info = new EditorInfo();
            var connection = root.findFocus().onCreateInputConnection(info);
            assertNotNull(connection);
            assertEquals(EditorInfo.IME_ACTION_SEND, info.imeOptions & EditorInfo.IME_MASK_ACTION);
            assertTrue(connection.commitText("fixture", 1));
            settleMainLooper();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            assertTrue("a bfixture".equalsIgnoreCase(composer.getText().toString()));
            assertEquals(composer, root.findFocus());
            assertFalse(controller.isTurnInFlight());
            controller.onOverlayEnvironmentChanged(false, false, false);
        });
    }

    @Test
    public void sheetWindowStaysFullScreenBehindKeyboardWithoutGapAndAppliesImePaddingOnce() {
        runWithExpandedSheet(controller -> {
            assertTrue(controller.debugRootView().findViewById(R.id.alpha_overlay_input).isFocused());
            android.view.WindowManager.LayoutParams sheetLp = org.robolectric.util.ReflectionHelpers.getField(
                controller,
                "sheetLayoutParams"
            );
            assertNotNull(sheetLp);
            assertEquals(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING,
                sheetLp.softInputMode & android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
            );
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                assertEquals(0, sheetLp.getFitInsetsTypes());
            }

            View footer = controller.debugSheetFooterContainer();
            assertNotNull(footer);
            org.robolectric.util.ReflectionHelpers.setField(controller, "navBottomInsetPx", 48);
            org.robolectric.util.ReflectionHelpers.setField(controller, "imeBottomInsetPx", 820);
            org.robolectric.util.ReflectionHelpers.callInstanceMethod(
                controller,
                "syncSheetFullContainerLayout",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(
                    AlphaOverlaySheetPhysics.SheetBounds.class,
                    new AlphaOverlaySheetPhysics.SheetBounds(2400, 1440, 200)
                )
            );
            int dp12 = Math.round(12f * app.getResources().getDisplayMetrics().density);
            assertEquals(820 + dp12, footer.getPaddingBottom());

            org.robolectric.util.ReflectionHelpers.setField(controller, "imeBottomInsetPx", 0);
            org.robolectric.util.ReflectionHelpers.callInstanceMethod(
                controller,
                "syncSheetFullContainerLayout",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(
                    AlphaOverlaySheetPhysics.SheetBounds.class,
                    new AlphaOverlaySheetPhysics.SheetBounds(2400, 1440, 200)
                )
            );
            assertEquals(48 + dp12, footer.getPaddingBottom());
        });
    }

    @Test
    public void collapseToPillForBackSyncDetachesSheetWindowImmediatelyWithoutSleep() {
        runWithExpandedSheet(controller -> {
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            org.robolectric.util.ReflectionHelpers.setField(controller, "imeBottomInsetPx", 0);
            boolean collapsed = controller.collapseToPillForBackSync(400L);
            assertTrue(collapsed);
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            assertFalse(Boolean.TRUE.equals(org.robolectric.util.ReflectionHelpers.getField(
                controller,
                "sheetWindowAttached"
            )));
            assertFalse(controller.collapseToPillForBackSync(400L));
            controller.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, null);
            focusExpandedSheet(controller);
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            assertFalse(controller.debugRootView().findViewById(R.id.alpha_overlay_input).isFocused());
        });
    }

    @Test
    public void messagesScrollLockedAndApprovalCardAboveKeyboardRaisesSheetHeight() {
        runWithExpandedSheet(controller -> {
            View root = controller.debugRootView();
            ScrollView messagesScroll = root.findViewById(R.id.alpha_overlay_messages);
            assertNotNull(messagesScroll);

            int heightBeforeDrag = controller.currentSheetHeightPx();
            long t = 5000L;
            MotionEvent down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 180f, 200f, 0);
            MotionEvent move = MotionEvent.obtain(t, t + 16L, MotionEvent.ACTION_MOVE, 180f, 520f, 0);
            MotionEvent up = MotionEvent.obtain(t, t + 32L, MotionEvent.ACTION_UP, 180f, 640f, 0);
            messagesScroll.dispatchTouchEvent(down);
            messagesScroll.dispatchTouchEvent(move);
            messagesScroll.dispatchTouchEvent(up);
            down.recycle();
            move.recycle();
            up.recycle();
            settleMainLooper();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            assertEquals(heightBeforeDrag, controller.currentSheetHeightPx());

            controller.setImeBottomInsetForTest(360);
            settleMainLooper();
            int imeHeightWithoutReview = controller.currentSheetHeightPx();

            AtomicReference<Boolean> decision = new AtomicReference<>();
            controller.onTrackedProposalReview(
                "review-cal-1",
                "action",
                "Open new calendar event draft:",
                "Team standup tomorrow at 9:00 AM",
                "Approve",
                "Cancel",
                decision::set
            );
            settleMainLooper();

            int imeHeightWithReview = controller.currentSheetHeightPx();
            assertTrue(imeHeightWithReview >= imeHeightWithoutReview);
            View messagesList = ((ViewGroup) root.findViewById(R.id.alpha_overlay_messages)).getChildAt(0);
            assertNotNull(findDescendant(messagesList, null, "Open new calendar event draft:"));
            assertTrue(messagesList.getPaddingTop() >= 8);

            TextView cancelBtn = (TextView) findDescendant(messagesList, null, "Cancel");
            assertNotNull(cancelBtn);
            assertTrue(cancelBtn instanceof android.widget.Button);
            assertTrue(cancelBtn.isFocusable());
            assertFalse(cancelBtn.isFocusableInTouchMode());
            assertTrue(cancelBtn.getFilterTouchesWhenObscured());
            assertTrue(cancelBtn.getMinHeight() >= Math.round(48f * root.getResources().getDisplayMetrics().density));
            assertTrue(cancelBtn.performClick());
            settleMainLooper();
            assertEquals(Boolean.FALSE, decision.get());
        });
    }

    @Test
    public void turnFailureLogSummaryRedactsSecretsAndEmailsWhilePreservingDiagnostics() throws Exception {
        JSONObject payload = new JSONObject()
            .put("failureKind", "provider_issue")
            .put("code", "upstream_502")
            .put("cloudCode", "cloud_gateway_error")
            .put("message", "Bearer secretToken123 failed for owner@example.com with api_key=sk-test1234567890abcdef");
        AlphaOverlayChatClient.TurnError classified = AlphaOverlayChatClient.classifyTurnFailure(payload);
        String summary = AlphaOverlayChatClient.formatTurnFailureLogSummary("sse-error", 502, payload, classified);
        assertTrue(summary.contains("source=sse-error"));
        assertTrue(summary.contains("http=502"));
        assertTrue(summary.contains("failureKind=provider_issue"));
        assertTrue(summary.contains("code=upstream_502"));
        assertTrue(summary.contains("cloudCode=cloud_gateway_error"));
        assertFalse(summary.contains("secretToken123"));
        assertFalse(summary.contains("owner@example.com"));
        assertFalse(summary.contains("sk-test1234567890abcdef"));
    }
}

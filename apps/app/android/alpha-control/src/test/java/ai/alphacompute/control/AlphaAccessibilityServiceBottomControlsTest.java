package ai.alphacompute.control;

import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Assert;
import org.junit.Test;

public final class AlphaAccessibilityServiceBottomControlsTest {

    private static final int SCREEN_HEIGHT = 2400;
    private static final float DENSITY = 3f;

    private static final class FakeNode implements AlphaAccessibilityService.BottomControlNode {
        private final boolean visible;
        private final boolean scrollable;
        private final boolean clickable;
        private final boolean editable;
        private final boolean checkable;
        private final boolean selected;
        private final int left;
        private final int top;
        private final int right;
        private final int bottom;
        private final List<AlphaAccessibilityService.BottomControlNode> children;

        FakeNode(
            boolean visible,
            boolean scrollable,
            boolean clickable,
            boolean editable,
            boolean checkable,
            boolean selected,
            int left,
            int top,
            int right,
            int bottom,
            AlphaAccessibilityService.BottomControlNode... children
        ) {
            this.visible = visible;
            this.scrollable = scrollable;
            this.clickable = clickable;
            this.editable = editable;
            this.checkable = checkable;
            this.selected = selected;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
            this.children = new ArrayList<>(Arrays.asList(children));
        }

        @Override public boolean isVisibleToUser() {
            return visible;
        }

        @Override public boolean isScrollable() {
            return scrollable;
        }

        @Override public boolean isClickable() {
            return clickable;
        }

        @Override public boolean isEditable() {
            return editable;
        }

        @Override public boolean isCheckable() {
            return checkable;
        }

        @Override public boolean isSelected() {
            return selected;
        }

        @Override public void fillBoundsInScreen(int[] outLtrb) {
            outLtrb[0] = left;
            outLtrb[1] = top;
            outLtrb[2] = right;
            outLtrb[3] = bottom;
        }

        @Override public int getChildCount() {
            return children.size();
        }

        @Override public AlphaAccessibilityService.BottomControlNode getChild(int index) {
            return children.get(index);
        }
    }

    private static FakeNode container(AlphaAccessibilityService.BottomControlNode... children) {
        return new FakeNode(true, false, false, false, false, false, 0, 0, 1080, SCREEN_HEIGHT, children);
    }

    private static FakeNode scrollableList(AlphaAccessibilityService.BottomControlNode... rows) {
        return new FakeNode(true, true, false, false, false, false, 0, 200, 1080, SCREEN_HEIGHT, rows);
    }

    private static FakeNode clickableRow(int top, int bottom) {
        return new FakeNode(true, false, true, false, false, false, 0, top, 1080, bottom);
    }

    private static FakeNode editableField(int top, int bottom) {
        return new FakeNode(true, false, true, true, false, false, 24, top, 900, bottom);
    }

    @Test
    public void scrollingListRowsInBottomBandDoNotTriggerBottomInteractiveControls() {
        FakeNode root = container(
            scrollableList(
                clickableRow(1800, 1980),
                clickableRow(2000, 2180),
                clickableRow(2190, 2360)
            )
        );
        Assert.assertFalse(
            AlphaAccessibilityService.hasBottomInteractiveControls(root, "com.example.feed", SCREEN_HEIGHT, DENSITY)
        );
    }

    @Test
    public void nestedClickableInsideScrollableContainerIsIgnored() {
        FakeNode cardWrapper = new FakeNode(
            true,
            false,
            false,
            false,
            false,
            false,
            0,
            2100,
            1080,
            2360,
            clickableRow(2160, 2340)
        );
        FakeNode root = container(scrollableList(cardWrapper));
        Assert.assertFalse(
            AlphaAccessibilityService.hasBottomInteractiveControls(root, "com.example.notes", SCREEN_HEIGHT, DENSITY)
        );
    }

    @Test
    public void fixedBottomNavBarAndComposerOutsideScrollableTriggerDetection() {
        FakeNode fixedBottomNav = container(
            scrollableList(clickableRow(2000, 2200)),
            new FakeNode(true, false, true, false, false, true, 0, 2220, 270, 2380)
        );
        Assert.assertTrue(
            AlphaAccessibilityService.hasBottomInteractiveControls(fixedBottomNav, "com.example.app", SCREEN_HEIGHT, DENSITY)
        );

        FakeNode fixedComposer = container(
            scrollableList(clickableRow(1900, 2150)),
            editableField(2210, 2350)
        );
        Assert.assertTrue(
            AlphaAccessibilityService.hasBottomInteractiveControls(fixedComposer, "com.example.chat", SCREEN_HEIGHT, DENSITY)
        );
    }

    @Test
    public void largeScrollableListDoesNotStarveSiblingFixedBottomBar() {
        AlphaAccessibilityService.BottomControlNode[] manyRows = new AlphaAccessibilityService.BottomControlNode[150];
        for (int i = 0; i < manyRows.length; i++) {
            manyRows[i] = clickableRow(200 + i * 10, 280 + i * 10);
        }
        FakeNode root = container(
            scrollableList(manyRows),
            new FakeNode(true, false, true, false, false, false, 0, 2230, 360, 2380)
        );
        Assert.assertTrue(
            AlphaAccessibilityService.hasBottomInteractiveControls(root, "com.example.mail", SCREEN_HEIGHT, DENSITY)
        );
    }

    @Test
    public void fixedPagerMeasuresBothButtonEdgesWithoutCountingScrolledRows() {
        var pager = container(scrollableList(clickableRow(1900, 2385)),
            new FakeNode(true, false, true, false, false, false, 44, 2140, 540, 2272),
            new FakeNode(true, false, true, false, false, false, 540, 2140, 1036, 2272));
        var controls = AlphaAccessibilityService.bottomControls(pager, "com.example.reader", SCREEN_HEIGHT, DENSITY);
        Assert.assertNotNull(controls);
        Assert.assertEquals("com.example.reader", controls.owner());
        Assert.assertEquals(SCREEN_HEIGHT - 2140, controls.topDepthPx());
        Assert.assertEquals(SCREEN_HEIGHT - 2272, controls.bottomDepthPx());
    }

    @Test
    public void launcherAndBrowserPackagesAlwaysReturnFalse() {
        FakeNode fixedBar = container(
            new FakeNode(true, false, true, false, false, false, 0, 2220, 360, 2380)
        );
        Assert.assertFalse(
            AlphaAccessibilityService.hasBottomInteractiveControls(fixedBar, "com.android.launcher3", SCREEN_HEIGHT, DENSITY)
        );
        Assert.assertFalse(
            AlphaAccessibilityService.hasBottomInteractiveControls(fixedBar, "ai.alphacompute.native.browser", SCREEN_HEIGHT, DENSITY)
        );
    }

    @Test
    public void skipsOverlayImeDividerAndSelfWindowsBeforeQueryingWindowRoot() {
        Assert.assertTrue(AlphaAccessibilityService.shouldSkipWindowRoot(
            AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY,
            null
        ));
        Assert.assertTrue(AlphaAccessibilityService.shouldSkipWindowRoot(
            AccessibilityWindowInfo.TYPE_INPUT_METHOD,
            "Gboard"
        ));
        Assert.assertTrue(AlphaAccessibilityService.shouldSkipWindowRoot(
            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER,
            null
        ));
        Assert.assertTrue(AlphaAccessibilityService.shouldSkipWindowRoot(
            AccessibilityWindowInfo.TYPE_APPLICATION,
            "AskAlphaOverlay"
        ));
        Assert.assertTrue(AlphaAccessibilityService.shouldSkipWindowRoot(
            AccessibilityWindowInfo.TYPE_SYSTEM,
            "AskAlphaOverlaySheet"
        ));
        Assert.assertTrue(AlphaAccessibilityService.shouldSkipWindowRoot(
            AccessibilityWindowInfo.TYPE_APPLICATION,
            "ai.alphacompute.alphaphone/Overlay"
        ));
        Assert.assertFalse(AlphaAccessibilityService.shouldSkipWindowRoot(
            AccessibilityWindowInfo.TYPE_APPLICATION,
            "Notes"
        ));
        Assert.assertFalse(AlphaAccessibilityService.shouldSkipWindowRoot(
            AccessibilityWindowInfo.TYPE_SYSTEM,
            "NotificationShade"
        ));
    }

    @Test
    public void coalescingRunnerExecutesOffCallerThreadAndCoalescesBursts() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            long callerThreadId = Thread.currentThread().getId();
            AtomicInteger executions = new AtomicInteger(0);
            AtomicReference<Long> workerThreadId = new AtomicReference<>(0L);
            CountDownLatch firstStarted = new CountDownLatch(1);
            CountDownLatch releaseFirst = new CountDownLatch(1);
            CountDownLatch secondFinished = new CountDownLatch(1);

            AlphaAccessibilityService.CoalescingRunner runner = new AlphaAccessibilityService.CoalescingRunner(executor, () -> {
                workerThreadId.set(Thread.currentThread().getId());
                int count = executions.incrementAndGet();
                if (count == 1) {
                    firstStarted.countDown();
                    try {
                        releaseFirst.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                } else {
                    secondFinished.countDown();
                }
            });

            runner.request();
            Assert.assertTrue(firstStarted.await(2, TimeUnit.SECONDS));
            for (int i = 0; i < 40; i++) {
                runner.request();
            }
            releaseFirst.countDown();
            Assert.assertTrue(secondFinished.await(2, TimeUnit.SECONDS));
            Assert.assertNotEquals(Long.valueOf(callerThreadId), workerThreadId.get());
            Assert.assertEquals(2, executions.get());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void systemUiForegroundCheckRunsOffCallerThreadAndNotifiesMainOnlyWhenConfirmed() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            long callerThreadId = Thread.currentThread().getId();
            AtomicReference<Long> checkThreadId = new AtomicReference<>(0L);
            AtomicReference<String> observedPkg = new AtomicReference<>("com.example.allowed");
            AtomicInteger listenerCalls = new AtomicInteger(0);
            CountDownLatch confirmedLatch = new CountDownLatch(1);

            AlphaAccessibilityService.dispatchSystemUiForegroundCheck(
                () -> {
                    checkThreadId.set(Thread.currentThread().getId());
                    return true;
                },
                worker,
                task -> {
                    task.run();
                    confirmedLatch.countDown();
                },
                () -> {
                    observedPkg.set("com.android.systemui");
                    listenerCalls.incrementAndGet();
                }
            );
            Assert.assertTrue(confirmedLatch.await(2, TimeUnit.SECONDS));
            Assert.assertNotEquals(Long.valueOf(callerThreadId), checkThreadId.get());
            Assert.assertEquals("com.android.systemui", observedPkg.get());
            Assert.assertEquals(1, listenerCalls.get());

            CountDownLatch transientChecked = new CountDownLatch(1);
            AlphaAccessibilityService.dispatchSystemUiForegroundCheck(
                () -> {
                    transientChecked.countDown();
                    return false;
                },
                worker,
                Runnable::run,
                () -> {
                    observedPkg.set("should-not-update");
                    listenerCalls.incrementAndGet();
                }
            );
            Assert.assertTrue(transientChecked.await(2, TimeUnit.SECONDS));
            Assert.assertEquals("com.android.systemui", observedPkg.get());
            Assert.assertEquals(1, listenerCalls.get());
        } finally {
            worker.shutdownNow();
        }
    }
}

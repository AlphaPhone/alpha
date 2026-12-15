package ai.alphacompute.control;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Assert;
import org.junit.Test;

public final class AlphaAccessibilityServiceSystemSheetTest {

    private static final int SCREEN_WIDTH = 1080;
    private static final int SCREEN_HEIGHT = 2424;

    private static final class FakeSheetNode implements AlphaAccessibilityService.SystemSheetNode {
        private final boolean visible;
        private final String resourceId;
        private final int left;
        private final int top;
        private final int right;
        private final int bottom;
        private final List<AlphaAccessibilityService.SystemSheetNode> children;

        FakeSheetNode(
            boolean visible,
            String resourceId,
            int left,
            int top,
            int right,
            int bottom,
            AlphaAccessibilityService.SystemSheetNode... children
        ) {
            this.visible = visible;
            this.resourceId = resourceId;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
            this.children = new ArrayList<>(Arrays.asList(children));
        }

        @Override public boolean isVisibleToUser() {
            return visible;
        }

        @Override public String getViewIdResourceName() {
            return resourceId;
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

        @Override public AlphaAccessibilityService.SystemSheetNode getChild(int index) {
            return children.get(index);
        }
    }

    @Test public void onlyNarrowSystemUiVolumeWindowsReserveAnEdgeOfTheChat() {
        String ui = "com.android.systemui";
        Assert.assertEquals(new AlphaAccessibilityService.VolumeRail(false, 901, 901, 802, 1059, 1759),
            AlphaAccessibilityService.volumeRail(ui, "VolumeDialog", 901, 802, 1059, 1759, SCREEN_WIDTH, SCREEN_HEIGHT, null));
        Assert.assertEquals(new AlphaAccessibilityService.VolumeRail(true, 901, 21, 802, 179, 1759),
            AlphaAccessibilityService.volumeRail(ui, "Volume: Media", 21, 802, 179, 1759, SCREEN_WIDTH, SCREEN_HEIGHT, null));
        Assert.assertNull(AlphaAccessibilityService.volumeRail("other", "VolumeDialog", 901, 802, 1059, 1759, SCREEN_WIDTH, SCREEN_HEIGHT, null));
        Assert.assertNull(AlphaAccessibilityService.volumeRail(ui, "NavigationBar", 901, 802, 1059, 1759, SCREEN_WIDTH, SCREEN_HEIGHT, null));
        Assert.assertNull(AlphaAccessibilityService.volumeRail(ui, "VolumeDialog", 0, 0, 1080, 2424, SCREEN_WIDTH, SCREEN_HEIGHT, null));
        Assert.assertNull(AlphaAccessibilityService.volumeRail(ui, "VolumeDialog", 450, 802, 608, 1759, SCREEN_WIDTH, SCREEN_HEIGHT, null));
    }

    @Test public void translatedRailRequiresAVisibleSystemUiVolumeControl() {
        String ui = "com.android.systemui";
        var slider = new FakeSheetNode(true, ui + ":id/volume_row_slider", 940, 870, 990, 1340);
        var root = new FakeSheetNode(true, null, 901, 802, 1059, 1759, slider);
        for (String title : List.of("Lautstärke", "音量", "مستوى الصوت", "")) {
            Assert.assertNotNull(AlphaAccessibilityService.volumeRail(ui, title, 901, 802, 1059, 1759,
                SCREEN_WIDTH, SCREEN_HEIGHT, root));
            Assert.assertNull(AlphaAccessibilityService.volumeRail("other", title, 901, 802, 1059, 1759,
                SCREEN_WIDTH, SCREEN_HEIGHT, root));
        }
        var hidden = new FakeSheetNode(false, ui + ":id/volume_dialog", 901, 802, 1059, 1759);
        Assert.assertNull(AlphaAccessibilityService.volumeRail(ui, null, 901, 802, 1059, 1759, SCREEN_WIDTH, SCREEN_HEIGHT, hidden));
    }

    @Test
    public void autofillSaveRootInAndroidPackageIsDetected() {
        FakeSheetNode root = new FakeSheetNode(
            true,
            "android:id/autofill_save",
            0,
            1520,
            SCREEN_WIDTH,
            SCREEN_HEIGHT,
            new FakeSheetNode(true, "android:id/autofill_save_no", 64, 2193, 520, 2319),
            new FakeSheetNode(true, "android:id/autofill_save_yes", 560, 2193, 1016, 2319)
        );
        Assert.assertTrue(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive("android", root, SCREEN_WIDTH, SCREEN_HEIGHT)
        );
    }

    @Test
    public void nestedAutofillButtonBarAndFillDialogAndResolverAreDetected() {
        FakeSheetNode buttonBarRoot = new FakeSheetNode(
            true,
            null,
            0,
            0,
            SCREEN_WIDTH,
            SCREEN_HEIGHT,
            new FakeSheetNode(
                true,
                "android:id/autofill_save_button_bar",
                0,
                2150,
                SCREEN_WIDTH,
                2350
            )
        );
        FakeSheetNode fillDialogRoot = new FakeSheetNode(
            true,
            null,
            0,
            0,
            SCREEN_WIDTH,
            SCREEN_HEIGHT,
            new FakeSheetNode(true, "android:id/autofill_dialog_container", 0, 1400, SCREEN_WIDTH, SCREEN_HEIGHT)
        );
        FakeSheetNode resolverRoot = new FakeSheetNode(
            true,
            null,
            0,
            0,
            SCREEN_WIDTH,
            SCREEN_HEIGHT,
            new FakeSheetNode(true, "android:id/resolver_list", 0, 1200, SCREEN_WIDTH, SCREEN_HEIGHT)
        );
        Assert.assertTrue(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive("android", buttonBarRoot, SCREEN_WIDTH, SCREEN_HEIGHT)
        );
        Assert.assertTrue(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive("android", fillDialogRoot, SCREEN_WIDTH, SCREEN_HEIGHT)
        );
        Assert.assertTrue(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive("android", resolverRoot, SCREEN_WIDTH, SCREEN_HEIGHT)
        );
    }

    @Test
    public void normalAndroidToastAndGenericDialogDoNotTriggerHide() {
        FakeSheetNode toastRoot = new FakeSheetNode(
            true,
            null,
            200,
            2000,
            880,
            2120,
            new FakeSheetNode(true, "android:id/message", 220, 2020, 860, 2100)
        );
        FakeSheetNode genericDialogRoot = new FakeSheetNode(
            true,
            "android:id/parentPanel",
            100,
            800,
            980,
            1500,
            new FakeSheetNode(true, "android:id/button1", 600, 1360, 920, 1460)
        );
        FakeSheetNode bareSystemWindow = new FakeSheetNode(true, null, 0, 0, SCREEN_WIDTH, 120);
        Assert.assertFalse(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive("android", toastRoot, SCREEN_WIDTH, SCREEN_HEIGHT)
        );
        Assert.assertFalse(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive("android", genericDialogRoot, SCREEN_WIDTH, SCREEN_HEIGHT)
        );
        Assert.assertFalse(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive("android", bareSystemWindow, SCREEN_WIDTH, SCREEN_HEIGHT)
        );
    }

    @Test
    public void invisibleZeroBoundsOrOffscreenAutofillMarkersDoNotTriggerHide() {
        FakeSheetNode invisibleSheet = new FakeSheetNode(
            false,
            "android:id/autofill_save",
            0,
            1520,
            SCREEN_WIDTH,
            SCREEN_HEIGHT
        );
        FakeSheetNode zeroBoundsSheet = new FakeSheetNode(
            true,
            "android:id/autofill_save",
            0,
            0,
            0,
            0
        );
        FakeSheetNode offscreenSheet = new FakeSheetNode(
            true,
            "android:id/autofill_save",
            0,
            SCREEN_HEIGHT + 10,
            SCREEN_WIDTH,
            SCREEN_HEIGHT + 400
        );
        Assert.assertFalse(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive("android", invisibleSheet, SCREEN_WIDTH, SCREEN_HEIGHT)
        );
        Assert.assertFalse(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive("android", zeroBoundsSheet, SCREEN_WIDTH, SCREEN_HEIGHT)
        );
        Assert.assertFalse(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive("android", offscreenSheet, SCREEN_WIDTH, SCREEN_HEIGHT)
        );
    }

    @Test
    public void nonAndroidPackagesAndNullRootsAreRejected() {
        FakeSheetNode spoofedAutofill = new FakeSheetNode(
            true,
            "android:id/autofill_save",
            0,
            1520,
            SCREEN_WIDTH,
            SCREEN_HEIGHT
        );
        Assert.assertFalse(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive(
                "ai.alphacompute.native.telegram",
                spoofedAutofill,
                SCREEN_WIDTH,
                SCREEN_HEIGHT
            )
        );
        Assert.assertFalse(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive(
                "com.example.app",
                spoofedAutofill,
                SCREEN_WIDTH,
                SCREEN_HEIGHT
            )
        );
        Assert.assertFalse(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive("android", null, SCREEN_WIDTH, SCREEN_HEIGHT)
        );
        Assert.assertFalse(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive("", spoofedAutofill, SCREEN_WIDTH, SCREEN_HEIGHT)
        );
        Assert.assertFalse(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive(null, spoofedAutofill, SCREEN_WIDTH, SCREEN_HEIGHT)
        );
    }

    @Test
    public void markerPredicateAcceptsExactSystemSheetIdsOnly() {
        Assert.assertTrue(AlphaAccessibilityService.isSystemBottomSheetMarker("android:id/autofill_save"));
        Assert.assertTrue(AlphaAccessibilityService.isSystemBottomSheetMarker("ANDROID:ID/AUTOFILL_SAVE_YES"));
        Assert.assertTrue(AlphaAccessibilityService.isSystemBottomSheetMarker("android:id/autofill_save_no"));
        Assert.assertTrue(AlphaAccessibilityService.isSystemBottomSheetMarker("android:id/autofill_sheet_scroll_view"));
        Assert.assertTrue(AlphaAccessibilityService.isSystemBottomSheetMarker("android:id/autofill_dialog_list"));
        Assert.assertTrue(AlphaAccessibilityService.isSystemBottomSheetMarker("android:id/chooser_row"));
        Assert.assertFalse(AlphaAccessibilityService.isSystemBottomSheetMarker("com.example:id/autofill_save"));
        Assert.assertFalse(AlphaAccessibilityService.isSystemBottomSheetMarker("android:id/message"));
        Assert.assertFalse(AlphaAccessibilityService.isSystemBottomSheetMarker(""));
        Assert.assertFalse(AlphaAccessibilityService.isSystemBottomSheetMarker(null));
    }

    @Test
    public void android14PlusIntentResolverSharesheetIsDetectedOnlyWhenVisibleInViewport() {
        Assert.assertTrue(AlphaAccessibilityService.isIntentResolverPackage("com.android.intentresolver"));
        Assert.assertTrue(AlphaAccessibilityService.isIntentResolverPackage(" COM.GOOGLE.ANDROID.INTENTRESOLVER "));
        Assert.assertFalse(AlphaAccessibilityService.isIntentResolverPackage("com.example.intentresolver"));
        Assert.assertFalse(AlphaAccessibilityService.isIntentResolverPackage("com.android.intentresolver.fake"));
        Assert.assertFalse(AlphaAccessibilityService.isIntentResolverPackage("ai.alphacompute.native.messages"));
        Assert.assertFalse(AlphaAccessibilityService.isIntentResolverPackage(""));
        Assert.assertFalse(AlphaAccessibilityService.isIntentResolverPackage(null));

        FakeSheetNode sharesheetRoot = new FakeSheetNode(
            true,
            null,
            0,
            1350,
            SCREEN_WIDTH,
            SCREEN_HEIGHT,
            new FakeSheetNode(true, "com.android.intentresolver:id/targets_grid", 0, 1600, SCREEN_WIDTH, 2260)
        );
        Assert.assertTrue(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive(
                "com.android.intentresolver",
                sharesheetRoot,
                SCREEN_WIDTH,
                SCREEN_HEIGHT
            )
        );
        Assert.assertTrue(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive(
                "com.google.android.intentresolver",
                sharesheetRoot,
                SCREEN_WIDTH,
                SCREEN_HEIGHT
            )
        );

        FakeSheetNode invisibleSheet = new FakeSheetNode(false, null, 0, 1350, SCREEN_WIDTH, SCREEN_HEIGHT);
        FakeSheetNode zeroBoundsSheet = new FakeSheetNode(true, null, 0, 0, 0, 0);
        FakeSheetNode offscreenSheet = new FakeSheetNode(true, null, 0, SCREEN_HEIGHT + 20, SCREEN_WIDTH, SCREEN_HEIGHT + 500);
        Assert.assertFalse(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive(
                "com.android.intentresolver",
                invisibleSheet,
                SCREEN_WIDTH,
                SCREEN_HEIGHT
            )
        );
        Assert.assertFalse(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive(
                "com.android.intentresolver",
                zeroBoundsSheet,
                SCREEN_WIDTH,
                SCREEN_HEIGHT
            )
        );
        Assert.assertFalse(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive(
                "com.android.intentresolver",
                offscreenSheet,
                SCREEN_WIDTH,
                SCREEN_HEIGHT
            )
        );
        Assert.assertFalse(
            AlphaAccessibilityService.isSystemBottomSheetWindowActive(
                "com.android.intentresolver",
                null,
                SCREEN_WIDTH,
                SCREEN_HEIGHT
            )
        );
    }
}

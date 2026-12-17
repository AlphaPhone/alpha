package ai.alphacompute.alphaphone.widget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import ai.alphacompute.alphaphone.R;
import ai.alphacompute.alphaphone.overlay.AlphaVoiceInteractionService;
import android.app.Application;
import android.app.PendingIntent;
import android.content.Intent;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowPendingIntent;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class AlphaWidgetThemeTest {

    @Test
    public void curatedSixPacksResolveExactPaletteColorsAndDistinctDrawables() {
        AlphaWidgetTheme.WidgetPalette inkDark = AlphaWidgetTheme.resolvePalette("ink-dark", false);
        assertEquals("ink-dark", inkDark.id());
        assertTrue(inkDark.isDark());
        assertTrue(inkDark.isCuratedPack());
        assertEquals(R.drawable.alpha_day_widget_bg_ink_dark, inkDark.dayBackgroundRes());
        assertEquals(R.drawable.alpha_search_widget_bg_ink_dark, inkDark.searchBackgroundRes());
        assertEquals(0xFFFFFFFF, inkDark.foregroundColor());
        assertEquals(0xFF9A9A9A, inkDark.mutedColor());
        assertEquals(0xFFFFFFFF, inkDark.accentColor());
        assertTrue(inkDark.isAlphaDefaultPalette());
        assertEquals(R.drawable.alpha_agenda_widget_bg_alpha, inkDark.agendaBackgroundRes());
        assertEquals(0xFFFFFFFF, inkDark.agendaPrimaryColor());
        assertEquals(0xD9FFFFFF, inkDark.agendaSecondaryColor());
        assertEquals(R.drawable.alpha_widget_tile_alpha, inkDark.dayTileBackgroundRes());
        assertEquals(0xFFFFFFFF, inkDark.dayTilePrimaryColor());
        assertEquals(0xCCFFFFFF, inkDark.dayTileSecondaryColor());
        assertEquals(R.drawable.alpha_widget_mark_plate_alpha, inkDark.searchMarkBackgroundRes());
        assertEquals(0xFFFFFFFF, inkDark.searchMarkTintColor());
        assertEquals(0xFFFFFFFF, inkDark.iconTintColor());

        AlphaWidgetTheme.WidgetPalette crispLight = AlphaWidgetTheme.resolvePalette("crisp-light", true);
        assertEquals("crisp-light", crispLight.id());
        assertFalse(crispLight.isDark());
        assertTrue(crispLight.isCuratedPack());
        assertEquals(R.drawable.alpha_day_widget_bg_crisp_light, crispLight.dayBackgroundRes());
        assertEquals(R.drawable.alpha_search_widget_bg_crisp_light, crispLight.searchBackgroundRes());
        assertEquals(0xFF000000, crispLight.foregroundColor());
        assertEquals(0xFF666666, crispLight.mutedColor());
        assertEquals(0xFF0000FF, crispLight.accentColor());

        AlphaWidgetTheme.WidgetPalette tokyoNight = AlphaWidgetTheme.resolvePalette("  Tokyo-Night  ", false);
        assertEquals("tokyo-night", tokyoNight.id());
        assertTrue(tokyoNight.isDark());
        assertEquals(R.drawable.alpha_day_widget_bg_tokyo_night, tokyoNight.dayBackgroundRes());
        assertEquals(R.drawable.alpha_search_widget_bg_tokyo_night, tokyoNight.searchBackgroundRes());
        assertEquals(0xFFC7D2F3, tokyoNight.foregroundColor());
        assertEquals(0xFF9CA4BB, tokyoNight.mutedColor());
        assertEquals(0xFF7AA8FE, tokyoNight.accentColor());

        AlphaWidgetTheme.WidgetPalette gruvbox = AlphaWidgetTheme.resolvePalette("gruvbox", false);
        assertEquals("gruvbox", gruvbox.id());
        assertEquals(R.drawable.alpha_day_widget_bg_gruvbox, gruvbox.dayBackgroundRes());
        assertEquals(R.drawable.alpha_search_widget_bg_gruvbox, gruvbox.searchBackgroundRes());
        assertEquals(0xFFEADBBE, gruvbox.foregroundColor());
        assertEquals(0xFFBAAE9C, gruvbox.mutedColor());
        assertEquals(0xFFF1BA44, gruvbox.accentColor());

        AlphaWidgetTheme.WidgetPalette catppuccin = AlphaWidgetTheme.resolvePalette("catppuccin", false);
        assertEquals("catppuccin", catppuccin.id());
        assertEquals(R.drawable.alpha_day_widget_bg_catppuccin, catppuccin.dayBackgroundRes());
        assertEquals(R.drawable.alpha_search_widget_bg_catppuccin, catppuccin.searchBackgroundRes());
        assertEquals(0xFFCED7F0, catppuccin.foregroundColor());
        assertEquals(0xFFAAAFC2, catppuccin.mutedColor());
        assertEquals(0xFFCCA6FC, catppuccin.accentColor());

        AlphaWidgetTheme.WidgetPalette everforest = AlphaWidgetTheme.resolvePalette("everforest", false);
        assertEquals("everforest", everforest.id());
        assertEquals(R.drawable.alpha_day_widget_bg_everforest, everforest.dayBackgroundRes());
        assertEquals(R.drawable.alpha_search_widget_bg_everforest, everforest.searchBackgroundRes());
        assertEquals(0xFFD9D1BA, everforest.foregroundColor());
        assertEquals(0xFFADB2A2, everforest.mutedColor());
        assertEquals(0xFFA7C788, everforest.accentColor());

        Set<Integer> dayDrawables = new HashSet<>();
        Set<Integer> searchDrawables = new HashSet<>();
        for (AlphaWidgetTheme.WidgetPalette p : new AlphaWidgetTheme.WidgetPalette[] {
            inkDark, crispLight, tokyoNight, gruvbox, catppuccin, everforest
        }) {
            dayDrawables.add(p.dayBackgroundRes());
            searchDrawables.add(p.searchBackgroundRes());
            assertNotEquals(p.dayBackgroundRes(), p.searchBackgroundRes());
        }
        assertEquals(6, dayDrawables.size());
        assertEquals(6, searchDrawables.size());

        AlphaWidgetTheme.WidgetPalette dynamicDark = AlphaWidgetTheme.resolvePalette("material-you", true);
        assertFalse(dynamicDark.isCuratedPack());
        assertTrue(dynamicDark.isDark());
        assertTrue(dynamicDark.isAlphaDefaultPalette());
        assertEquals(R.drawable.alpha_day_widget_bg, dynamicDark.dayBackgroundRes());
        assertEquals(R.drawable.alpha_search_widget_bg, dynamicDark.searchBackgroundRes());
        assertEquals(0xFFFFFFFF, dynamicDark.foregroundColor());
        assertEquals(0xFF9A9A9A, dynamicDark.mutedColor());
        assertEquals(0xFFFFFFFF, dynamicDark.accentColor());

        AlphaWidgetTheme.WidgetPalette dynamicLight = AlphaWidgetTheme.resolvePalette(null, false);
        assertFalse(dynamicLight.isCuratedPack());
        assertFalse(dynamicLight.isDark());
        assertTrue(dynamicLight.isAlphaDefaultPalette());
        assertEquals(R.drawable.alpha_day_widget_bg, dynamicLight.dayBackgroundRes());
        assertEquals(R.drawable.alpha_search_widget_bg, dynamicLight.searchBackgroundRes());
        assertEquals(dynamicDark, AlphaWidgetTheme.resolvePalette("unknown-theme", true));

        assertEquals(R.drawable.alpha_widget_icon_plate_dark, inkDark.iconPlateBackgroundRes());
        assertEquals(R.drawable.alpha_widget_icon_plate_light, crispLight.iconPlateBackgroundRes());
        assertEquals(R.drawable.alpha_widget_tile_alpha, crispLight.dayTileBackgroundRes());
        assertEquals(0xFF000000, crispLight.iconTintColor());
        assertFalse(tokyoNight.isAlphaDefaultPalette());
        assertEquals(R.drawable.alpha_widget_tile_dark, tokyoNight.dayTileBackgroundRes());
        assertEquals(tokyoNight.accentColor(), tokyoNight.iconTintColor());
        assertEquals(gruvbox.accentColor(), gruvbox.dayTileSecondaryColor());
        assertEquals(catppuccin.accentColor(), catppuccin.searchMarkTintColor());
        assertEquals(everforest.accentColor(), everforest.iconTintColor());
    }

    @Test
    public void searchTargetPrefersNativeOverlayThenAssistantThenNullFallback() {
        Set<String> allInstalled = Set.of(
            AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE,
            AlphaWidgetTheme.NATIVE_ASSISTANT_PACKAGE
        );
        AlphaWidgetTheme.LaunchTarget askOverlay = AlphaWidgetTheme.resolveSearchTarget(false, allInstalled::contains);
        assertNotNull(askOverlay);
        assertEquals(AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE, askOverlay.packageName());
        assertEquals(AlphaWidgetTheme.NATIVE_OVERLAY_ACTIVITY, askOverlay.className());
        assertEquals(AlphaWidgetTheme.ACTION_OVERLAY_ASK_ALPHA, askOverlay.action());
        assertEquals("search-widget", askOverlay.launchSource());
        assertFalse(askOverlay.startVoice());

        AlphaWidgetTheme.LaunchTarget voiceOverlay = AlphaWidgetTheme.resolveSearchTarget(true, allInstalled::contains);
        assertNotNull(voiceOverlay);
        assertEquals(AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE, voiceOverlay.packageName());
        assertTrue(voiceOverlay.startVoice());

        Set<String> assistantOnly = Set.of(AlphaWidgetTheme.NATIVE_ASSISTANT_PACKAGE);
        AlphaWidgetTheme.LaunchTarget assistantTarget = AlphaWidgetTheme.resolveSearchTarget(true, assistantOnly::contains);
        assertNotNull(assistantTarget);
        assertEquals(AlphaWidgetTheme.NATIVE_ASSISTANT_PACKAGE, assistantTarget.packageName());
        assertEquals(AlphaWidgetTheme.NATIVE_ASSISTANT_ACTIVITY, assistantTarget.className());
        assertEquals(Intent.ACTION_MAIN, assistantTarget.action());
        assertTrue(assistantTarget.startVoice());

        assertNull(AlphaWidgetTheme.resolveSearchTarget(false, pkg -> false));
        assertNull(AlphaWidgetTheme.resolveSearchTarget(true, null));
    }

    @Test
    public void dayTargetPrefersCalendarThenOverlayThenAssistantThenNullFallback() {
        AlphaWidgetTheme.LaunchTarget nativeCalendar = AlphaWidgetTheme.resolveDayTarget(
            Set.of(AlphaWidgetTheme.NATIVE_CALENDAR_PACKAGE, AlphaWidgetTheme.SUITE_CALENDAR_PACKAGE)::contains
        );
        assertNotNull(nativeCalendar);
        assertEquals(AlphaWidgetTheme.NATIVE_CALENDAR_PACKAGE, nativeCalendar.packageName());
        assertEquals(AlphaWidgetTheme.NATIVE_CALENDAR_ACTIVITY, nativeCalendar.className());
        assertEquals("day-widget", nativeCalendar.launchSource());

        Set<String> fullSuite = Set.of(
            AlphaWidgetTheme.SUITE_CALENDAR_PACKAGE,
            AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE,
            AlphaWidgetTheme.NATIVE_ASSISTANT_PACKAGE
        );
        AlphaWidgetTheme.LaunchTarget calendar = AlphaWidgetTheme.resolveDayTarget(fullSuite::contains);
        assertNotNull(calendar);
        assertEquals(AlphaWidgetTheme.SUITE_CALENDAR_PACKAGE, calendar.packageName());
        assertEquals(AlphaWidgetTheme.SUITE_APP_ACTIVITY, calendar.className());
        assertEquals("day-widget", calendar.launchSource());
        assertFalse(calendar.startVoice());

        Set<String> overlayAndAssistant = Set.of(
            AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE,
            AlphaWidgetTheme.NATIVE_ASSISTANT_PACKAGE
        );
        AlphaWidgetTheme.LaunchTarget overlay = AlphaWidgetTheme.resolveDayTarget(overlayAndAssistant::contains);
        assertNotNull(overlay);
        assertEquals(AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE, overlay.packageName());
        assertEquals(AlphaWidgetTheme.ACTION_OVERLAY_ASK_ALPHA, overlay.action());

        Set<String> assistantOnly = Set.of(AlphaWidgetTheme.NATIVE_ASSISTANT_PACKAGE);
        AlphaWidgetTheme.LaunchTarget assistant = AlphaWidgetTheme.resolveDayTarget(assistantOnly::contains);
        assertNotNull(assistant);
        assertEquals(AlphaWidgetTheme.NATIVE_ASSISTANT_PACKAGE, assistant.packageName());

        assertNull(AlphaWidgetTheme.resolveDayTarget(pkg -> false));
    }

    @Test
    public void commsTargetPrefersNativeMessagesThenThinMessagesThenNativePhoneThenOverlay() {
        Set<String> full = Set.of(
            AlphaWidgetTheme.NATIVE_MESSAGES_PACKAGE,
            AlphaWidgetTheme.SUITE_MESSAGES_PACKAGE,
            AlphaWidgetTheme.NATIVE_PHONE_PACKAGE,
            AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE
        );
        AlphaWidgetTheme.LaunchTarget nativeMsg = AlphaWidgetTheme.resolveCommsTarget(full::contains);
        assertNotNull(nativeMsg);
        assertEquals(AlphaWidgetTheme.NATIVE_MESSAGES_PACKAGE, nativeMsg.packageName());
        assertEquals(AlphaWidgetTheme.NATIVE_MESSAGES_ACTIVITY, nativeMsg.className());
        assertEquals("comms-widget", nativeMsg.launchSource());

        AlphaWidgetTheme.LaunchTarget suiteMsg = AlphaWidgetTheme.resolveCommsTarget(
            Set.of(AlphaWidgetTheme.SUITE_MESSAGES_PACKAGE, AlphaWidgetTheme.NATIVE_PHONE_PACKAGE)::contains
        );
        assertNotNull(suiteMsg);
        assertEquals(AlphaWidgetTheme.SUITE_MESSAGES_PACKAGE, suiteMsg.packageName());
        assertEquals(AlphaWidgetTheme.SUITE_APP_ACTIVITY, suiteMsg.className());

        AlphaWidgetTheme.LaunchTarget nativePhone = AlphaWidgetTheme.resolveCommsTarget(
            Set.of(AlphaWidgetTheme.NATIVE_PHONE_PACKAGE, AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE)::contains
        );
        assertNotNull(nativePhone);
        assertEquals(AlphaWidgetTheme.NATIVE_PHONE_PACKAGE, nativePhone.packageName());
        assertEquals(AlphaWidgetTheme.NATIVE_PHONE_ACTIVITY, nativePhone.className());

        AlphaWidgetTheme.LaunchTarget overlay = AlphaWidgetTheme.resolveCommsTarget(
            Set.of(AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE)::contains
        );
        assertNotNull(overlay);
        assertEquals(AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE, overlay.packageName());
        assertNull(AlphaWidgetTheme.resolveCommsTarget(pkg -> false));
    }

    @Test
    public void mailAndClockTargetsPreferSuiteAppsThenOverlayThenAssistant() {
        AlphaWidgetTheme.LaunchTarget nativeMail = AlphaWidgetTheme.resolveMailTarget(
            Set.of(AlphaWidgetTheme.NATIVE_INBOX_PACKAGE, AlphaWidgetTheme.SUITE_INBOX_PACKAGE)::contains
        );
        assertNotNull(nativeMail);
        assertEquals(AlphaWidgetTheme.NATIVE_INBOX_PACKAGE, nativeMail.packageName());
        assertEquals(AlphaWidgetTheme.NATIVE_INBOX_ACTIVITY, nativeMail.className());
        assertEquals("mail-widget", nativeMail.launchSource());

        AlphaWidgetTheme.LaunchTarget mail = AlphaWidgetTheme.resolveMailTarget(
            Set.of(AlphaWidgetTheme.SUITE_INBOX_PACKAGE, AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE)::contains
        );
        assertNotNull(mail);
        assertEquals(AlphaWidgetTheme.SUITE_INBOX_PACKAGE, mail.packageName());
        assertEquals(AlphaWidgetTheme.SUITE_APP_ACTIVITY, mail.className());
        assertEquals("mail-widget", mail.launchSource());

        AlphaWidgetTheme.LaunchTarget mailFallback = AlphaWidgetTheme.resolveMailTarget(
            Set.of(AlphaWidgetTheme.NATIVE_ASSISTANT_PACKAGE)::contains
        );
        assertNotNull(mailFallback);
        assertEquals(AlphaWidgetTheme.NATIVE_ASSISTANT_PACKAGE, mailFallback.packageName());
        assertNull(AlphaWidgetTheme.resolveMailTarget(pkg -> false));

        AlphaWidgetTheme.LaunchTarget nativeClock = AlphaWidgetTheme.resolveClockTarget(
            Set.of(AlphaWidgetTheme.NATIVE_CLOCK_PACKAGE, AlphaWidgetTheme.SUITE_CLOCK_PACKAGE)::contains
        );
        assertNotNull(nativeClock);
        assertEquals(AlphaWidgetTheme.NATIVE_CLOCK_PACKAGE, nativeClock.packageName());
        assertEquals(AlphaWidgetTheme.NATIVE_CLOCK_ACTIVITY, nativeClock.className());
        assertEquals("clock-widget", nativeClock.launchSource());

        AlphaWidgetTheme.LaunchTarget clock = AlphaWidgetTheme.resolveClockTarget(
            Set.of(AlphaWidgetTheme.SUITE_CLOCK_PACKAGE, AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE)::contains
        );
        assertNotNull(clock);
        assertEquals(AlphaWidgetTheme.SUITE_CLOCK_PACKAGE, clock.packageName());
        assertEquals(AlphaWidgetTheme.SUITE_APP_ACTIVITY, clock.className());
        assertEquals("clock-widget", clock.launchSource());

        AlphaWidgetTheme.LaunchTarget clockFallback = AlphaWidgetTheme.resolveClockTarget(
            Set.of(AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE)::contains
        );
        assertNotNull(clockFallback);
        assertEquals(AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE, clockFallback.packageName());
        assertNull(AlphaWidgetTheme.resolveClockTarget(pkg -> false));
    }

    @Test
    public void briefTargetPrefersNativeNotesThenWorkflowsThenSuiteNotesThenRemindersThenOverlay() {
        AlphaWidgetTheme.LaunchTarget nativeNotes = AlphaWidgetTheme.resolveBriefTarget(
            Set.of(
                AlphaWidgetTheme.NATIVE_NOTES_PACKAGE,
                AlphaWidgetTheme.SUITE_WORKFLOWS_PACKAGE,
                AlphaWidgetTheme.SUITE_NOTES_PACKAGE
            )::contains
        );
        assertNotNull(nativeNotes);
        assertEquals(AlphaWidgetTheme.NATIVE_NOTES_PACKAGE, nativeNotes.packageName());
        assertEquals(AlphaWidgetTheme.NATIVE_NOTES_ACTIVITY, nativeNotes.className());
        assertEquals("brief-widget", nativeNotes.launchSource());

        AlphaWidgetTheme.LaunchTarget nativeWorkflows = AlphaWidgetTheme.resolveBriefTarget(
            Set.of(AlphaWidgetTheme.NATIVE_WORKFLOWS_PACKAGE, AlphaWidgetTheme.SUITE_WORKFLOWS_PACKAGE)::contains
        );
        assertNotNull(nativeWorkflows);
        assertEquals(AlphaWidgetTheme.NATIVE_WORKFLOWS_PACKAGE, nativeWorkflows.packageName());
        assertEquals(AlphaWidgetTheme.NATIVE_WORKFLOWS_ACTIVITY, nativeWorkflows.className());

        AlphaWidgetTheme.LaunchTarget nativeReminders = AlphaWidgetTheme.resolveBriefTarget(
            Set.of(AlphaWidgetTheme.NATIVE_REMINDERS_PACKAGE, AlphaWidgetTheme.SUITE_WORKFLOWS_PACKAGE)::contains
        );
        assertNotNull(nativeReminders);
        assertEquals(AlphaWidgetTheme.NATIVE_REMINDERS_PACKAGE, nativeReminders.packageName());
        assertEquals(AlphaWidgetTheme.NATIVE_REMINDERS_ACTIVITY, nativeReminders.className());

        AlphaWidgetTheme.LaunchTarget workflows = AlphaWidgetTheme.resolveBriefTarget(
            Set.of(AlphaWidgetTheme.SUITE_WORKFLOWS_PACKAGE, AlphaWidgetTheme.SUITE_NOTES_PACKAGE)::contains
        );
        assertNotNull(workflows);
        assertEquals(AlphaWidgetTheme.SUITE_WORKFLOWS_PACKAGE, workflows.packageName());
        assertEquals(AlphaWidgetTheme.SUITE_APP_ACTIVITY, workflows.className());

        AlphaWidgetTheme.LaunchTarget suiteNotes = AlphaWidgetTheme.resolveBriefTarget(
            Set.of(AlphaWidgetTheme.SUITE_NOTES_PACKAGE, AlphaWidgetTheme.SUITE_REMINDERS_PACKAGE)::contains
        );
        assertNotNull(suiteNotes);
        assertEquals(AlphaWidgetTheme.SUITE_NOTES_PACKAGE, suiteNotes.packageName());

        AlphaWidgetTheme.LaunchTarget reminders = AlphaWidgetTheme.resolveBriefTarget(
            Set.of(AlphaWidgetTheme.SUITE_REMINDERS_PACKAGE)::contains
        );
        assertNotNull(reminders);
        assertEquals(AlphaWidgetTheme.SUITE_REMINDERS_PACKAGE, reminders.packageName());

        assertNull(AlphaWidgetTheme.resolveBriefTarget(pkg -> false));
    }

    @Test
    public void formatUnreadBadgeAndSanitizeTextBoundValuesCleanly() {
        assertEquals("", AlphaWidgetTheme.formatUnreadBadge(-5));
        assertEquals("", AlphaWidgetTheme.formatUnreadBadge(0));
        assertEquals("1", AlphaWidgetTheme.formatUnreadBadge(1));
        assertEquals("99", AlphaWidgetTheme.formatUnreadBadge(99));
        assertEquals("99+", AlphaWidgetTheme.formatUnreadBadge(100));
        assertEquals("99+", AlphaWidgetTheme.formatUnreadBadge(420));

        assertNull(AlphaWidgetTheme.sanitizeText(null, 40));
        assertNull(AlphaWidgetTheme.sanitizeText("   \n\r  ", 40));
        assertEquals("Hello world", AlphaWidgetTheme.sanitizeText("  Hello\nworld  ", 40));
        assertEquals("12345", AlphaWidgetTheme.sanitizeText("1234567890", 5));
    }

    @Test
    public void buildActivityIntentAndPendingIntentUseDirectActivityForNativeTargetsAndBroadcastForFallback() {
        Application app = RuntimeEnvironment.getApplication();
        AlphaWidgetTheme.LaunchTarget voiceTarget = new AlphaWidgetTheme.LaunchTarget(
            AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE,
            AlphaWidgetTheme.NATIVE_OVERLAY_ACTIVITY,
            AlphaWidgetTheme.ACTION_OVERLAY_ASK_ALPHA,
            "search-widget",
            true
        );

        Intent intent = AlphaWidgetTheme.buildActivityIntent(voiceTarget);
        assertEquals(AlphaWidgetTheme.ACTION_OVERLAY_ASK_ALPHA, intent.getAction());
        assertNotNull(intent.getComponent());
        assertEquals(AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE, intent.getComponent().getPackageName());
        String voiceAlias = AlphaWidgetTheme.NATIVE_OVERLAY_PACKAGE + ".AlphaTrustedAsk";
        assertEquals(voiceAlias, intent.getComponent().getClassName());
        var plain = new AlphaWidgetTheme.LaunchTarget(
            voiceTarget.packageName(), voiceTarget.className(), voiceTarget.action(), voiceTarget.launchSource(), false);
        assertEquals(AlphaWidgetTheme.NATIVE_OVERLAY_ACTIVITY, AlphaWidgetTheme.buildActivityIntent(plain).getComponent().getClassName());
        assertEquals("search-widget", intent.getStringExtra(AlphaWidgetTheme.EXTRA_LAUNCH_SOURCE));
        assertEquals("search-widget", intent.getStringExtra(AlphaVoiceInteractionService.EXTRA_ENTRY_SOURCE));
        assertTrue(intent.getBooleanExtra(AlphaWidgetTheme.EXTRA_START_VOICE, false));
        assertTrue(intent.getBooleanExtra(AlphaVoiceInteractionService.EXTRA_START_VOICE, false));
        assertEquals(
            Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP,
            intent.getFlags()
        );

        Intent fallback = new Intent(app, AlphaSearchWidgetProvider.class)
            .setAction(AlphaSearchWidgetProvider.ACTION_LAUNCH_VOICE);
        PendingIntent nativePending = AlphaWidgetTheme.buildPendingIntent(app, 202, voiceTarget, fallback);
        ShadowPendingIntent shadowNative = shadowOf(nativePending);
        assertTrue(shadowNative.isActivityIntent());
        assertTrue((shadowNative.getFlags() & PendingIntent.FLAG_IMMUTABLE) != 0);
        assertTrue((shadowNative.getFlags() & PendingIntent.FLAG_UPDATE_CURRENT) != 0);
        assertEquals(voiceAlias, shadowNative.getSavedIntent().getComponent().getClassName());

        PendingIntent fallbackPending = AlphaWidgetTheme.buildPendingIntent(app, 202, null, fallback);
        ShadowPendingIntent shadowFallback = shadowOf(fallbackPending);
        assertTrue(shadowFallback.isBroadcastIntent());
        assertEquals(AlphaSearchWidgetProvider.ACTION_LAUNCH_VOICE, shadowFallback.getSavedIntent().getAction());
    }
}

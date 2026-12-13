package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

import ai.alphacompute.alphaphone.AlphaHeadlessNoticeActivity.Decision;
import ai.alphacompute.alphaphone.AlphaHeadlessNoticeActivity.Opening;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Test;

public final class AlphaHeadlessNoticeRoutingTest {
    @Test
    public void coldTapWaitsForTheSameOwnerAndDispatchesOnlyOnceWhenReady() {
        var owner = new AlphaAgentCredentials.Owner("owner", 12, "owner");
        var opening = new Opening(owner, 100);
        var session = new AlphaAgentService.Session(20, "owner");
        assertEquals(Decision.WAIT, opening.check(owner, null, true, 100));
        assertEquals(Decision.WAIT, opening.check(owner, null, true, 500));
        assertEquals(Decision.OPEN, opening.check(owner, session, true, 3_000));
        assertEquals(Decision.DISCARD, opening.check(owner, session, true, 3_001));
        assertEquals(Decision.DISCARD, opening.check(owner, new AlphaAgentService.Session(21, "owner"), true, 3_002));
        assertEquals(Decision.OPEN, new Opening(owner, 100).check(owner, session, true, 100));
    }

    @Test
    public void cancelLockSignOutAndChangedGenerationRevokeWaitingNotificationEvenAfterReturning() {
        var owner = new AlphaAgentCredentials.Owner("owner", 12, "owner");
        var session = new AlphaAgentService.Session(20, "owner");
        var cancelled = new Opening(owner, 100);
        cancelled.cancel();
        assertEquals(Decision.DISCARD, cancelled.check(owner, session, true, 101));
        var locked = new Opening(owner, 100);
        assertEquals(Decision.DISCARD, locked.check(owner, null, false, 101));
        assertEquals(Decision.DISCARD, locked.check(owner, session, true, 102));
        var signedOut = new AlphaAgentCredentials.Owner("device", 0, "device");
        var other = new AlphaAgentCredentials.Owner("other", 12, "other");
        var relinked = new AlphaAgentCredentials.Owner("owner", 13, "owner");
        for (var changed : new AlphaAgentCredentials.Owner[] { null, signedOut, other, relinked }) {
            var opening = new Opening(owner, 100);
            assertEquals(Decision.WAIT, opening.check(owner, null, true, 100));
            assertEquals(Decision.DISCARD, opening.check(changed, session, true, 101));
            assertEquals(Decision.DISCARD, opening.check(owner, session, true, 102));
        }
        assertEquals(Decision.DISCARD, new Opening(signedOut, 100).check(signedOut, null, true, 102));
    }

    @Test
    public void notificationRejectsUnrelatedSessionsStaleReadinessAndTimeRollback() {
        var owner = new AlphaAgentCredentials.Owner("owner", 12, "owner");
        var session = new AlphaAgentService.Session(20, "owner");
        for (var invalid : List.of(new AlphaAgentService.Session(0, "owner"), new AlphaAgentService.Session(20, "other"))) {
            assertEquals(Decision.DISCARD, new Opening(owner, 100).check(owner, invalid, true, 101));
        }
        assertEquals(Decision.DISCARD, new Opening(owner, 100).check(owner, session, true, 99));
        long expires = 100 + AlphaHeadlessNoticeActivity.MAX_WAIT_MS;
        var opening = new Opening(owner, 100);
        assertEquals(Decision.WAIT, opening.check(owner, null, true, expires - 1));
        assertEquals(Decision.EXPIRED, opening.check(owner, session, true, expires));
        assertEquals(Decision.DISCARD, opening.check(owner, session, true, expires + 1));
    }

    @Test
    public void googleDisconnectRetiresOnlyTheAcknowledgedGrantAndSameLiveCredential() throws Exception {
        var owner = new ai.eliza.plugins.signin.CredentialPolicy.Custody.Active(1, "first",
            new ai.eliza.plugins.signin.CredentialPolicy.Account("user", "org"), 100, 1);
        assertEquals("first", InboxNoticeDelivery.requireActiveCredential(owner, 99, null));
        assertEquals("first", InboxNoticeDelivery.requireActiveCredential(owner, 99, "first"));
        assertThrows(SecurityException.class, () -> InboxNoticeDelivery.requireActiveCredential(owner, 100, "first"));
        assertThrows(SecurityException.class, () -> InboxNoticeDelivery.requireActiveCredential(owner, 99, "second"));
        assertThrows(SecurityException.class, () -> InboxNoticeDelivery.requireActiveCredential(null, 99, "first"));
        var request = new org.json.JSONObject().put("grantId", "grant-1").toString().getBytes(StandardCharsets.UTF_8);
        var reply = new org.json.JSONObject().put("ok", true).toString().getBytes(StandardCharsets.UTF_8);
        assertEquals("grant-1", InboxNoticeDelivery.disconnectedGrant(request, reply));
        assertEquals("grant-1", InboxNoticeDelivery.disconnectedGrant(request, new byte[0]));
        for (var bad : List.of(new org.json.JSONObject().put("ok", false),
            new org.json.JSONObject().put("error", "revoked"), new org.json.JSONObject().put("grantId", "grant-2"))) {
            assertThrows(SecurityException.class,
                () -> InboxNoticeDelivery.disconnectedGrant(request, bad.toString().getBytes(StandardCharsets.UTF_8)));
        }
        assertThrows(SecurityException.class, () -> InboxNoticeDelivery.disconnectedGrant("{}".getBytes(StandardCharsets.UTF_8), reply));
    }

    @Test
    public void nativeInboxOffersOnlyMailboxScopedSettingsAndNeverAnUnqualifiedRevoke() {
        for (String method : List.of("status", "configure", "withdraw")) {
            assertTrue(InboxNoticeDelivery.nativeSetting(method));
        }
        for (String method : List.of("pending", "notificationSettings", "withdrawAll", "reset")) {
            assertFalse(InboxNoticeDelivery.nativeSetting(method));
        }
        assertEquals("grant_123-ABC", InboxNoticeDelivery.requireGrant("grant_123-ABC"));
        assertThrows(SecurityException.class, () -> InboxNoticeDelivery.requireGrant(null));
        for (Object invalid : List.of(org.json.JSONObject.NULL, "", " ", "../all", 123, "x".repeat(257))) {
            assertThrows(SecurityException.class, () -> InboxNoticeDelivery.requireGrant(invalid));
        }
    }

    @Test
    public void nativeMailboxStatusDoesNotExposeOtherGrantsOrOwnerFields() throws Exception {
        var raw = new org.json.JSONObject().put("status", "retrying").put("grantId", "first")
            .put("credentialId", "private").put("incompleteCatchup", true).put("deniedNotices", 4);
        var current = InboxNoticeDelivery.nativeStatus(raw, "first", false);
        assertEquals("retrying", current.getString("status"));
        assertFalse(current.getBoolean("notificationsAllowed"));
        assertFalse(current.getBoolean("otherMailbox"));
        assertTrue(current.getBoolean("incompleteCatchup"));
        assertEquals(4, current.getInt("deniedNotices"));
        assertFalse(current.has("grantId"));
        assertFalse(current.has("credentialId"));
        var other = InboxNoticeDelivery.nativeStatus(raw, "second", true);
        assertEquals("disabled", other.getString("status"));
        assertTrue(other.getBoolean("otherMailbox"));
        assertTrue(other.getBoolean("notificationsAllowed"));
        assertEquals(3, other.length());
        raw.remove("grantId");
        assertThrows(SecurityException.class, () -> InboxNoticeDelivery.nativeStatus(raw, "first", false));
        var empty = InboxNoticeDelivery.nativeStatus(raw.put("status", "disabled"), "first", false);
        assertFalse(empty.getBoolean("otherMailbox"));
        assertEquals("disabled", empty.getString("status"));
    }

    @Test
    public void nativeInboxTapRejectsStaleOwnerClockReceiptAndPriorLedgerEntry() throws Exception {
        var owner = new AlphaAgentService.Session(30, "owner");
        var offered = new InboxNoticeDelivery.NativeTap("ticket", "opaque", true, owner, 5);
        assertTrue(offered.valid("ticket", owner, 5));
        assertFalse(offered.valid("another", owner, 5));
        assertFalse(offered.valid("ticket", null, 5));
        assertFalse(offered.valid("ticket", new AlphaAgentService.Session(31, "owner"), 5));
        assertFalse(offered.valid("ticket", new AlphaAgentService.Session(30, "other"), 5));
        assertFalse(offered.valid("ticket", owner, 4));
        assertFalse(offered.valid("ticket", owner, 30005));
        var captured = new org.json.JSONObject().put("token", "second").put("question", true);
        assertTrue(InboxNoticeDelivery.matchesCapture("first", captured, true));
        assertFalse(InboxNoticeDelivery.matchesCapture("second", captured, true));
        assertFalse(InboxNoticeDelivery.matchesCapture("first", captured, false));
        assertFalse(InboxNoticeDelivery.matchesCapture("first", new org.json.JSONObject(), true));
    }

    @Test
    public void headlessNoticeMountAdmitsRemindersAndCalendarWhileKeepingSignalGatedAndPreservingLauncherScope() {
        for (String headlessShown : List.of(
            "/slack/conversations/T1/C1",
            "/slack/conversations/T1/C1/1700000002.000100",
            "/slack/drafts/slack-draft-00000000-0000-4000-8000-000000000001",
            "/telegram/chats/user:2",
            "/telegram/proposals/2",
            "/chat",
            "/reminders",
            "/calendar"
        )) {
            assertTrue(headlessShown, AlphaAgentNoticeMount.shows(headlessShown, true));
        }

        for (String rejected : List.of(
            "",
            "/chat/1",
            "/automations",
            "/tasks",
            "/clock",
            "/signal",
            "/signal/chats/uuid:abc-123",
            "/signal/chats/../etc",
            "https://evil.example/slack",
            "javascript:alert(1)"
        )) {
            assertFalse(rejected, AlphaAgentNoticeMount.shows(rejected, true));
        }

        assertFalse(AlphaAgentNoticeMount.shows("/reminders", false));
        assertFalse(AlphaAgentNoticeMount.shows("/calendar", false));
        assertFalse(AlphaAgentNoticeMount.shows("/signal", false));
        assertTrue(AlphaAgentNoticeMount.shows("/slack/conversations/T1/C1", false));
        assertTrue(AlphaAgentNoticeMount.shows("/telegram/chats/user:2", false));
        assertTrue(AlphaAgentNoticeMount.shows("/chat", false));
    }

    @Test
    public void tapActivityRoutesToHeadlessTrampolineWhenHeadlessAndMainActivityWhenLauncher() {
        assertEquals(AlphaHeadlessNoticeActivity.class, InboxNoticeDelivery.tapActivityClass(true));
        assertEquals(MainActivity.class, InboxNoticeDelivery.tapActivityClass(false));
        assertEquals(AlphaHeadlessNoticeActivity.class, AlphaAgentNoticesPlugin.tapActivityClass(true));
        assertEquals(MainActivity.class, AlphaAgentNoticesPlugin.tapActivityClass(false));
    }

    @Test
    public void headlessNoticeTargetResolutionMapsEverySupportedAppAndRejectsUnsafeUris() {
        AlphaHeadlessNoticeActivity.NativeNoticeTarget slackChannel =
            AlphaHeadlessNoticeActivity.resolveNativeTarget("alphaphone://slack/conversations/T123/C456");
        assertNotNull(slackChannel);
        assertEquals("slack", slackChannel.view());
        assertEquals("alpha://slack/conversations/T123/C456", slackChannel.alphaUri());

        AlphaHeadlessNoticeActivity.NativeNoticeTarget slackThread =
            AlphaHeadlessNoticeActivity.resolveNativeTarget("alphaphone://slack/conversations/T123/C456/1700000002.000100");
        assertNotNull(slackThread);
        assertEquals("slack", slackThread.view());
        assertEquals("alpha://slack/conversations/T123/C456/1700000002.000100", slackThread.alphaUri());

        AlphaHeadlessNoticeActivity.NativeNoticeTarget slackDraft =
            AlphaHeadlessNoticeActivity.resolveNativeTarget("alphaphone://slack/drafts/slack-draft-00000000-0000-4000-8000-000000000001");
        assertNotNull(slackDraft);
        assertEquals("slack", slackDraft.view());
        assertEquals("alpha://slack/list", slackDraft.alphaUri());

        AlphaHeadlessNoticeActivity.NativeNoticeTarget telegramChat =
            AlphaHeadlessNoticeActivity.resolveNativeTarget("alphaphone://telegram/chats/user:42");
        assertNotNull(telegramChat);
        assertEquals("telegram", telegramChat.view());
        assertEquals("alpha://telegram/notice/user:42", telegramChat.alphaUri());

        AlphaHeadlessNoticeActivity.NativeNoticeTarget proposal =
            AlphaHeadlessNoticeActivity.resolveNativeTarget("alphaphone://telegram/proposals/7");
        assertNotNull(proposal);
        assertEquals("alpha://telegram/notice", proposal.alphaUri());
        assertNull(AlphaHeadlessNoticeActivity.resolveNativeTarget("alphaphone://telegram/chats/user:42?draft=text"));
        assertNull(AlphaHeadlessNoticeActivity.resolveNativeTarget("alphaphone://telegram/chats/not-a-peer"));

        AlphaHeadlessNoticeActivity.NativeNoticeTarget signalChat =
            AlphaHeadlessNoticeActivity.resolveNativeTarget("alphaphone://signal/chats/alice-1");
        assertNotNull(signalChat);
        assertEquals("signal", signalChat.view());
        assertEquals("alpha://signal/chats/alice-1", signalChat.alphaUri());

        AlphaHeadlessNoticeActivity.NativeNoticeTarget chatThread =
            AlphaHeadlessNoticeActivity.resolveNativeTarget(
                "alphaphone://chat?notificationId=00000000-0000-4000-8000-000000000001&conversationId=11111111-1111-4111-8111-111111111111"
            );
        assertNotNull(chatThread);
        assertEquals("assistant", chatThread.view());
        assertEquals("alpha://assistant/thread/11111111-1111-4111-8111-111111111111", chatThread.alphaUri());

        AlphaHeadlessNoticeActivity.NativeNoticeTarget chatRoot =
            AlphaHeadlessNoticeActivity.resolveNativeTarget("alphaphone://chat?notificationId=00000000-0000-4000-8000-000000000001");
        assertNotNull(chatRoot);
        assertEquals("assistant", chatRoot.view());
        assertEquals("alpha://assistant/", chatRoot.alphaUri());

        AlphaHeadlessNoticeActivity.NativeNoticeTarget reminders =
            AlphaHeadlessNoticeActivity.resolveNativeTarget("alphaphone://reminders");
        assertNotNull(reminders);
        assertEquals("reminders", reminders.view());
        assertEquals("alpha://reminders/", reminders.alphaUri());

        AlphaHeadlessNoticeActivity.NativeNoticeTarget calendar =
            AlphaHeadlessNoticeActivity.resolveNativeTarget("alphaphone://calendar");
        assertNotNull(calendar);
        assertEquals("calendar", calendar.view());
        assertEquals("alpha://calendar/", calendar.alphaUri());

        AlphaHeadlessNoticeActivity.NativeNoticeTarget inbox =
            AlphaHeadlessNoticeActivity.resolveNativeTarget("alphaphone://inbox");
        assertNotNull(inbox);
        assertEquals("inbox", inbox.view());
        assertEquals("alpha://inbox/", inbox.alphaUri());

        for (String unsafe : List.of(
            "",
            "alphaphone://slack/channel/C1",
            "alphaphone://slack/conversations/T1/C1?thread=other",
            "alphaphone://slack/conversations/T1/C1/invalid",
            "alphaphone://slack/conversations//C1",
            "https://slack.com/conversations/T1/C1",
            "http://example.com/inbox",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "intent://slack/conversations/T1/C1",
            "custom://inbox",
            "alphaphone://unknown/view"
        )) {
            assertNull(unsafe, AlphaHeadlessNoticeActivity.resolveNativeTarget(unsafe));
        }
    }

    // spec/app/assistant/chats.md, "A hit opens its conversation around its message, and another conversation only while the turn and the composer are free"
    @Test
    public void chatNoticePreservesBothIdsAndRefusesAmbiguousRoutes() {
        String conversation = "11111111-1111-4111-8111-111111111111";
        String message = "22222222-2222-4222-8222-222222222222";
        String link = "alphaphone://chat?notificationId=00000000-0000-4000-8000-000000000001&messageId=" + message;
        String full = link + "&conversationId=" + conversation;
        var target = AlphaHeadlessNoticeActivity.resolveNativeTarget(full);
        assertNotNull(target);
        assertEquals("alpha://assistant/thread/" + conversation + "?messageId=" + message, target.alphaUri());
        String upper = full.replace(message, "ABCDEF22-2222-4222-8222-222222222222");
        assertEquals("alpha://assistant/thread/" + conversation + "?messageId=abcdef22-2222-4222-8222-222222222222",
            AlphaHeadlessNoticeActivity.resolveNativeTarget(upper).alphaUri());
        for (String invalid : List.of(link, full + "&messageId=" + conversation, full + "&prompt=send",
            full.replace("notificationId=", "notificationId=bad-"),
            full + "#other", full.replace(message, "../other"), full.replace(conversation, "bogus"))) {
            assertNull(invalid, AlphaHeadlessNoticeActivity.resolveNativeTarget(invalid));
        }
    }

    @Test
    public void coreManifestRegistersHeadlessNoticeTrampolineAndRemovesSlackOAuthCollision() throws Exception {
        Path manifestPath = Path.of("manifests/core/AndroidManifest.xml");
        if (!Files.exists(manifestPath)) {
            manifestPath = Path.of("apps/app/android/app/manifests/core/AndroidManifest.xml");
        }
        String xml = new String(Files.readAllBytes(manifestPath), StandardCharsets.UTF_8);
        int notice = xml.indexOf("android:name=\".AlphaHeadlessNoticeActivity\"");
        assertTrue(notice > 0);
        String entry = xml.substring(notice, xml.indexOf("/>", notice));
        assertTrue(entry.contains("android:exported=\"false\""));
        assertTrue(entry.contains("android:noHistory=\"true\""));
        assertTrue(entry.contains("android:excludeFromRecents=\"true\""));
        assertFalse(entry.contains("Theme.NoDisplay"));
        assertTrue(xml.contains("android:name=\".AlphaSlackReturn\""));
        assertTrue(xml.contains("android:name=\".AlphaSlackReturnActivity\""));
        assertTrue(xml.contains("tools:node=\"remove\""));
        assertFalse(xml.contains("android.intent.category.LAUNCHER"));
        assertFalse(xml.contains("android.intent.category.HOME"));
    }
}

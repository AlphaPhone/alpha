package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.ActionOpenReceipt;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.PhoneOpen;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.ChannelPolicy.FailCode;
import ai.eliza.os.agent.ChannelPolicy.Outcome;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public final class AlphaHeadlessDeviceActionClientTest {
    private static final String TEST_AGENT_ID = "agent-12345";
    private static final String TEST_IDENTITY_ID = "owner-999";
    private static final String TEST_ENROLLMENT_ID = "enroll-abc";
    private static final String TEST_KEY = "a".repeat(64);
    private static final String TEST_DIGEST = "b".repeat(64);

    private ExecutorService testExecutor;

    private record RecordedRpc(String method, String path, String body, Map<String, Object> headers) {}

    private static final class RecordingLauncher implements AlphaHeadlessDeviceActionClient.ComposeLauncher {
        boolean installed = true;
        boolean allowOpen = true;
        final List<String> opened = new ArrayList<>();

        @Override public boolean isMessagesInstalled() {
            return installed;
        }

        @Override public boolean openComposeDraft(String phoneNumber, String recipientName, String body) {
            if (!allowOpen) return false;
            opened.add(phoneNumber + "|" + recipientName + "|" + body);
            return true;
        }
    }

    private static final class FakeDeviceActionExecutor implements AlphaHeadlessDeviceActionClient.DeviceActionExecutor {
        final Set<String> installedApps = new LinkedHashSet<>(List.of("messages", "phone", "contacts", "calendar", "browser"));
        boolean viewOpen = true;
        boolean telephonyReads = true;
        boolean display;
        boolean partial;

        @Override public boolean supportsSystemControls() { return display; }

        @Override public AlphaHeadlessDeviceActionClient.SystemTextSizeResult applySystemTextSize(
            AlphaHeadlessDeviceActionClient.SystemTextSizeOperation op, long epoch, java.util.function.BooleanSupplier current
        ) {
            if (!current.getAsBoolean()) return AlphaHeadlessDeviceActionClient.SystemTextSizeResult.unavailable();
            events.add("size:" + epoch);
            if (partial) throw new AlphaDisplayRequest.Unconfirmed();
            return new AlphaHeadlessDeviceActionClient.SystemTextSizeResult(true, 115);
        }
        boolean contactWrites = true;
        boolean calendarReads = true;
        ai.alphacompute.alphaphone.AlphaAgentService.Session calendarSession;
        Instant fixedNow = Instant.parse("2026-12-09T18:00:00Z");
        ZoneId fixedZone = ZoneId.of("America/Los_Angeles");

        final List<String> events = new ArrayList<>();
        boolean allowCompose = true;
        long requestedPhoneEpoch;
        Thread phoneWorker;
        ActionOpenReceipt phoneReply;
        String installedPhone = "ai.alphacompute.native.phone";
        boolean allowView = true;
        AlphaHeadlessDeviceActionClient.CallsReadResult callsResult =
            AlphaHeadlessDeviceActionClient.CallsReadResult.unavailable();
        AlphaHeadlessDeviceActionClient.MessagesReadResult messagesResult =
            AlphaHeadlessDeviceActionClient.MessagesReadResult.unavailable();
        AlphaHeadlessDeviceActionClient.LatestSenderResult latestSenderResult =
            AlphaHeadlessDeviceActionClient.LatestSenderResult.unavailable();
        AlphaHeadlessDeviceActionClient.ContactShowStatus contactShowStatus =
            AlphaHeadlessDeviceActionClient.ContactShowStatus.SHOWN;
        boolean allowContactCreate = true;
        AlphaHeadlessDeviceActionClient.ContactWriteStatus contactUpdateStatus =
            AlphaHeadlessDeviceActionClient.ContactWriteStatus.SAVED;
        AlphaHeadlessDeviceActionClient.ContactWriteStatus contactDeleteStatus =
            AlphaHeadlessDeviceActionClient.ContactWriteStatus.DELETED;
        boolean allowCalendarCreate = true;
        ActionOpenReceipt calendarReply;
        long requestedCalendarEpoch;
        ActionOpenReceipt calendarEditReply;
        AlphaHeadlessDeviceActionClient.CalendarDayReadResult calendarDayResult;
        AlphaHeadlessDeviceActionClient.CalendarNextReadResult calendarNextResult =
            AlphaHeadlessDeviceActionClient.CalendarNextReadResult.unavailable();
        ActionOpenReceipt reviewedAvailability;
        ActionOpenReceipt calendarDeleteReply;
        ActionOpenReceipt browserReply;

        @Override public boolean isAppInstalled(String appKey) {
            return installedApps.contains(appKey);
        }

        @Override public boolean supportsViewOpen() {
            return viewOpen;
        }

        @Override public boolean supportsTelephonyReads() {
            return telephonyReads;
        }

        @Override public boolean supportsContactWrites() {
            return contactWrites;
        }

        @Override public boolean supportsCalendarReads() {
            return calendarReads;
        }

        @Override public boolean currentCalendarSession(ai.alphacompute.alphaphone.AlphaAgentService.Session session) {
            return session.equals(calendarSession);
        }

        @Override public Instant now() {
            return fixedNow;
        }

        @Override public ZoneId timeZone() {
            return fixedZone;
        }

        @Override public boolean openComposeDraft(String phoneNumber, String recipientName, String body) {
            if (!allowCompose) return false;
            events.add("sms:" + phoneNumber + "|" + recipientName + "|" + body);
            return true;
        }

        @Override public PhoneOpen openPhone(String number, boolean dial, long servingEpoch) {
            requestedPhoneEpoch = servingEpoch;
            phoneWorker = Thread.currentThread();
            return PhoneOpen.dispatch(installedPhone, number, dial, () -> true, () -> {
                events.add((dial ? "dial:" : "keypad:") + (number == null ? "" : number));
                if (phoneReply != null) return phoneReply;
                String body = number == null ? "{\"view\":\"phone\"}" : "{\"view\":\"phone\",\"action\":\"dial_prefill\"}";
                return new ActionOpenReceipt(true, body, null);
            }, () -> events.add("system:" + number));
        }

        @Override public boolean openView(String viewName) {
            if (!allowView) return false;
            events.add("view:" + viewName);
            return true;
        }

        @Override public AlphaHeadlessDeviceActionClient.CallsReadResult readRecentCalls(boolean missedOnly, String window) {
            events.add("calls:" + missedOnly + ":" + window);
            return callsResult;
        }

        @Override public AlphaHeadlessDeviceActionClient.MessagesReadResult readRecentMessages(
            String window,
            boolean unreadOnly,
            String person
        ) {
            events.add("messages:" + window + ":" + unreadOnly + ":" + person);
            return messagesResult;
        }

        @Override public AlphaHeadlessDeviceActionClient.LatestSenderResult readLatestSmsSender(boolean includeAddress) {
            events.add("latest-sender:" + includeAddress);
            return latestSenderResult;
        }

        @Override public AlphaHeadlessDeviceActionClient.ContactShowStatus showContact(String query) {
            events.add("contact-show:" + query);
            return contactShowStatus;
        }

        @Override public boolean openContactCreateDraft(
            String displayName,
            List<String> phoneNumbers,
            List<String> emailAddresses
        ) {
            if (!allowContactCreate) return false;
            events.add("contact-create:" + displayName + "|" + phoneNumbers + "|" + emailAddresses);
            return true;
        }

        @Override public AlphaHeadlessDeviceActionClient.ResolvedContact findContact(String query) {
            if (query.equals("Nobody")) return null;
            if (query.equals("Jones")) return new AlphaHeadlessDeviceActionClient.ResolvedContact("", "", true);
            String name = query.equals("Sam") ? "Uncle Sam Jones" : query;
            return new AlphaHeadlessDeviceActionClient.ResolvedContact(name, null, false,
                new AlphaHeadlessDeviceActionClient.SavedContact(5, 50, name,
                    List.of(new AlphaHeadlessDeviceActionClient.ContactValue(71, "(415) 555-0100")),
                    List.of(new AlphaHeadlessDeviceActionClient.ContactValue(72, "old@example.com"))));
        }

        @Override public AlphaHeadlessDeviceActionClient.ContactWriteStatus updateContact(
            AlphaHeadlessDeviceActionClient.ContactUpdateOperation op, AlphaHeadlessDeviceActionClient.SavedContact contact
        ) {
            events.add("contact-update:" + contact.displayName());
            return contactUpdateStatus;
        }

        @Override public AlphaHeadlessDeviceActionClient.ContactWriteStatus deleteContact(
            AlphaHeadlessDeviceActionClient.SavedContact contact
        ) {
            events.add("contact-delete:" + contact.displayName());
            return contactDeleteStatus;
        }

        @Override public ActionOpenReceipt openCalendarCreateDraft(
            AlphaHeadlessDeviceActionClient.CalendarCreateLocalOperation op, long servingEpoch
        ) {
            requestedCalendarEpoch = servingEpoch;
            if (!allowCalendarCreate) return null;
            events.add("calendar-create:" + op.title());
            if (calendarReply != null) return calendarReply;
            return new ActionOpenReceipt(true, "{\"view\":\"calendar\",\"route\":\""
                + AlphaHeadlessDeviceActionClient.calendarDraftUri(op) + "\"}", null);
        }

        @Override public ActionOpenReceipt editLocalCalendarEvent(
            AlphaHeadlessDeviceActionClient.CalendarEditLocalOperation op, long servingEpoch
        ) {
            requestedCalendarEpoch = servingEpoch;
            events.add("calendar-edit:" + op.edit().eventTitle());
            return calendarEditReply;
        }

        @Override public AlphaHeadlessDeviceActionClient.CalendarDayReadResult readCalendarDay(String date, int days, long epoch) {
            events.add("calendar-day:" + date + ":" + days);
            return calendarDayResult;
        }

        @Override public AlphaHeadlessDeviceActionClient.CalendarNextReadResult readCalendarNext(long epoch) {
            events.add("calendar-next");
            return calendarNextResult;
        }

        @Override public ActionOpenReceipt reviewAvailability(ai.alphacompute.ipc.AlphaCalendarAvailability window, long epoch) {
            events.add("calendar-availability:" + window.start() + ":" + window.end() + ":" + window.timeZone() + ":" + epoch);
            return reviewedAvailability;
        }

        @Override public ActionOpenReceipt deleteLocalCalendarEvent(ai.alphacompute.ipc.AlphaCalendarDelete request, long epoch) {
            events.add("calendar-delete:" + request.name() + ":" + request.date() + ":" + request.time() + ":" + epoch);
            return calendarDeleteReply;
        }

        @Override public ActionOpenReceipt openBrowserUrl(String url, boolean newTab, long epoch) {
            events.add("browser-open:" + url + ":" + newTab);
            return browserReply != null ? browserReply : new ActionOpenReceipt(true,
                "{\"view\":\"browser\",\"url\":" + JSONObject.quote(url) + "}", null);
        }

        @Override public ActionOpenReceipt searchBrowser(String query, String site, long epoch) {
            events.add("browser-search:" + query + ":" + (site == null ? "" : site));
            return browserReply != null ? browserReply : new ActionOpenReceipt(true,
                "{\"view\":\"browser\",\"query\":" + JSONObject.quote(query)
                    + (site == null ? "" : ",\"site\":" + JSONObject.quote(site)) + "}", null);
        }

        @Override public ActionOpenReceipt showBrowserTabs(long epoch) {
            events.add("browser-tabs-show:" + epoch);
            return browserReply != null ? browserReply : new ActionOpenReceipt(true,
                "{\"view\":\"browser\",\"sheet\":\"tabs\"}", null);
        }

        @Override public ActionOpenReceipt findInBrowser(String text, long epoch) {
            events.add("browser-find:" + text);
            return browserReply != null ? browserReply : new ActionOpenReceipt(true,
                "{\"view\":\"browser\",\"action\":\"find\",\"text\":" + JSONObject.quote(text) + "}", null);
        }

        @Override public ActionOpenReceipt browserHistory(String action, long epoch) {
            events.add("browser-history:" + action);
            return browserReply != null ? browserReply : new ActionOpenReceipt(true,
                "{\"view\":\"browser\",\"action\":" + JSONObject.quote(action) + ",\"dispatched\":true}", null);
        }
    }

    @Before public void setUp() {
        testExecutor = Executors.newSingleThreadExecutor();
    }

    @After public void tearDown() {
        testExecutor.shutdownNow();
    }

    @Test public void slotForDeviceMatchesMediaReviewSha256ContractWithoutEscapingSlashes() throws Exception {
        String expectedJson = "[\"https://device.alpha.invalid\",\"" + TEST_AGENT_ID + "\",\"" + TEST_AGENT_ID + "\"]";
        assertEquals(
            expectedJson,
            AlphaHeadlessDeviceActionClient.formatJsStringArray("https://device.alpha.invalid", TEST_AGENT_ID, TEST_AGENT_ID)
        );
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] hash = md.digest(expectedJson.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(64);
        for (byte b : hash) {
            hex.append(Character.forDigit((b & 0xff) >>> 4, 16));
            hex.append(Character.forDigit(b & 15, 16));
        }
        assertEquals("device:" + hex, AlphaHeadlessDeviceActionClient.slotForDevice(TEST_AGENT_ID));
    }

    @Test public void ensureEnrolledRegistersAndCachesSmsComposeHeadersWithoutSmsSendOrBrowserOpen() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<RecordedRpc> calls = new ArrayList<>();
        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
            calls.add(new RecordedRpc(method, path, text, new LinkedHashMap<>(headers)));
            try {
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson("sms.compose.v1", "sms.compose.v2", "sms.send.v1", "screen.control.v1", "browser.open-new-tab.v1"));
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return statusJson(401, new JSONObject().put("error", "device_unauthorized"));
                }
                if ("POST".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_REGISTER.equals(path)) {
                    return okJson(new JSONObject()
                        .put("installationId", TEST_AGENT_ID)
                        .put("enrollmentId", TEST_ENROLLMENT_ID));
                }
                return statusJson(404, new JSONObject());
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };

        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            launcher,
            testExecutor
        );

        AlphaHeadlessDeviceActionClient.EnrollmentState state = client.ensureEnrolled(rpc, 7L);
        assertNotNull(state);
        assertEquals(TEST_AGENT_ID, state.agentId());
        assertEquals(TEST_ENROLLMENT_ID, state.enrollmentId());
        assertEquals(TEST_AGENT_ID, state.headers().get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_ID));
        assertEquals(TEST_KEY, state.headers().get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_KEY));
        assertEquals("sms.compose.v1,sms.compose.v2", state.headers().get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES));

        assertEquals(3, calls.size());
        RecordedRpc registerCall = calls.get(2);
        assertEquals(AlphaHeadlessDeviceActionClient.ROUTE_REGISTER, registerCall.path());
        JSONObject regJson = new JSONObject(registerCall.body());
        assertEquals("Alpha Phone", regJson.getString("label"));
        JSONArray caps = regJson.getJSONArray("capabilities");
        List<String> registered = new ArrayList<>();
        for (int i = 0; i < caps.length(); i++) {
            registered.add(caps.getString(i));
        }
        assertTrue(registered.contains("sms.compose.v1"));
        assertTrue(registered.contains("sms.compose.v2"));
        assertTrue(registered.contains("screen.control.v1"));
        assertFalse(registered.contains("sms.send.v1"));
        assertFalse(registered.contains("browser.open-new-tab.v1"));

        AlphaHeadlessDeviceActionClient.EnrollmentState cached = client.ensureEnrolled(rpc, 7L);
        assertEquals(state, cached);
        assertEquals(3, calls.size());
    }

    @Test public void ensureEnrolledReusesExistingContextWithoutReRegistering() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<String> paths = new ArrayList<>();
        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            paths.add(method + " " + path);
            try {
                if (AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson("sms.compose.v1", "sms.compose.v2"));
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return okJson(new JSONObject()
                        .put("agentId", TEST_AGENT_ID)
                        .put("installationId", TEST_AGENT_ID)
                        .put("subjectUserId", TEST_IDENTITY_ID)
                        .put("enrollmentId", TEST_ENROLLMENT_ID));
                }
                return statusJson(500, new JSONObject());
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };

        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            launcher,
            testExecutor
        );

        AlphaHeadlessDeviceActionClient.EnrollmentState state = client.ensureEnrolled(rpc, 1L);
        assertNotNull(state);
        assertEquals(List.of("GET /api/client-devices/capabilities", "GET /api/client-devices/context"), paths);
    }

    @Test public void unavailableOrMismatchedContextNeverReplacesAnEnrollment() throws Exception {
        for (int status : List.of(503, 403, 200)) {
            List<String> paths = new ArrayList<>();
            var offered = capabilitiesJson("sms.compose.v1", "screen.control.v1");
            var wrong = contextJson().put("installationId", "another");
            var device = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, new RecordingLauncher(), testExecutor);
            var state = device.ensureEnrolled((method, path, body, headers) -> {
                paths.add(method + " " + path);
                return AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path) ? okJson(offered) : statusJson(status, wrong);
            }, 1L);
            assertNull(state);
            assertEquals(List.of("GET /api/client-devices/capabilities", "GET /api/client-devices/context"), paths);
        }
    }

    @Test public void ensureEnrolledSkipsWhenNativeMessagesNotInstalled() {
        RecordingLauncher launcher = new RecordingLauncher();
        launcher.installed = false;
        List<String> calls = new ArrayList<>();
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            launcher,
            testExecutor
        );
        AlphaHeadlessDeviceActionClient.EnrollmentState state = client.ensureEnrolled(
            (m, p, b, h) -> {
                calls.add(p);
                return CompletableFuture.completedFuture(new AgentChannel.Response(200, new byte[0]));
            },
            1L
        );
        assertNull(state);
        assertTrue(calls.isEmpty());
    }

    @Test public void ensureEnrolledNegotiatesFullWaveBCapabilitiesWithoutSilentSendCallOrCamera() throws Exception {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        List<RecordedRpc> calls = new ArrayList<>();
        String[] serverCaps = new String[] {
            "sms.compose.v1", "sms.compose.v2", "sms.send.v1", "mms.send.v1",
            "messages.recent-read.v1", "sms.latest-sender.v1", "sms.latest-sender.v2",
            "phone.keypad.v1", "phone.dial.v1", "phone.call.v1", "contacts.lookup.v1",
            "views.telephony.v1", "calls.recent-read.v1",
            "contacts.show.v1", "contacts.draft.v1", "contacts.write.v1", "contacts.write.v2",
            "calendar.draft.v1", "calendar.edit-draft.v1", "calendar.day-read.v1",
            "calendar.next-read.v1", "calendar.availability-read.v1",
            "camera.capture-photo.v1", "camera.capture-lens.v1",
            "browser.open-new-tab.v1", "browser.search.v1", "browser.open-direct.v1", "screen.control.v1"
        };
        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
            calls.add(new RecordedRpc(method, path, text, new LinkedHashMap<>(headers)));
            try {
                if (AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson(serverCaps));
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return statusJson(401, new JSONObject().put("error", "device_unauthorized"));
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_REGISTER.equals(path)) {
                    return okJson(new JSONObject()
                        .put("installationId", TEST_AGENT_ID)
                        .put("enrollmentId", TEST_ENROLLMENT_ID));
                }
                return statusJson(404, new JSONObject());
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };

        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            exec,
            testExecutor
        );
        AlphaHeadlessDeviceActionClient.EnrollmentState state = client.ensureEnrolled(rpc, 9L);
        assertNotNull(state);
        List<String> expected = List.of(
            "sms.compose.v1", "sms.compose.v2", "messages.recent-read.v1",
            "sms.latest-sender.v1", "sms.latest-sender.v2",
            "phone.keypad.v1", "phone.dial.v1", "contacts.lookup.v1", "calls.recent-read.v1",
            "views.telephony.v1",
            "contacts.show.v1", "contacts.draft.v1", "contacts.write.v1", "contacts.write.v2",
            "calendar.draft.v1", "calendar.edit-draft.v1", "calendar.day-read.v1",
            "calendar.next-read.v1", "calendar.availability-read.v1",
            "browser.open-new-tab.v1", "browser.search.v1", "browser.open-direct.v1"
        );
        assertEquals(expected, state.capabilities());
        assertFalse(state.capabilities().contains("sms.send.v1"));
        assertFalse(state.capabilities().contains("mms.send.v1"));
        assertFalse(state.capabilities().contains("phone.call.v1"));
        assertFalse(state.capabilities().contains("camera.capture-photo.v1"));
        assertFalse(state.capabilities().contains("camera.capture-lens.v1"));
        assertTrue(state.capabilities().contains("browser.open-direct.v1"));
        assertFalse(state.headers().get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES)
            .toString().contains("browser.open-direct.v1"));
        assertEquals(state.headers(), client.browserTurnHeaders(state.headers(), AlphaFilesReply.Mode.TYPED));

        JSONObject regJson = new JSONObject(calls.get(2).body());
        JSONArray regCaps = regJson.getJSONArray("capabilities");
        List<String> registered = new ArrayList<>();
        for (int i = 0; i < regCaps.length(); i++) registered.add(regCaps.getString(i));
        assertTrue(registered.contains("screen.control.v1"));
        assertTrue(registered.contains("phone.dial.v1"));
        assertTrue(registered.contains("calendar.availability-read.v1"));
        assertFalse(registered.contains("phone.call.v1"));
        assertFalse(registered.contains("sms.send.v1"));
        assertFalse(registered.contains("camera.capture-photo.v1"));
    }

    @Test public void displaySizeUsesTheFiveAlphaStepsAndRejectsAmbiguousForms() throws Exception {
        var larger = new AlphaHeadlessDeviceActionClient.SystemTextSizeOperation("larger", null);
        var smaller = new AlphaHeadlessDeviceActionClient.SystemTextSizeOperation("smaller", null);
        int[] sizes = {75, 100, 115, 130, 150};
        for (int i = 0; i < sizes.length; i++) {
            assertEquals(sizes[Math.min(4, i + 1)], AlphaHeadlessDeviceActionClient.nextTextSize(sizes[i], larger));
            assertEquals(sizes[Math.max(0, i - 1)], AlphaHeadlessDeviceActionClient.nextTextSize(sizes[i], smaller));
        }
        assertEquals(0, AlphaHeadlessDeviceActionClient.nextTextSize(85, larger));
        for (int[] pair : new int[][] {{50, 75}, {88, 100}, {114, 115}, {140, 130}, {141, 150}, {200, 150}}) {
            assertEquals(pair[1], AlphaHeadlessDeviceActionClient.nextTextSize(100,
                new AlphaHeadlessDeviceActionClient.SystemTextSizeOperation(null, pair[0])));
        }
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(new JSONObject()
            .put("type", "system_text_size").put("change", "larger").put("percent", 100)));
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(new JSONObject()
            .put("type", "system_text_size").put("percent", 105.5)));
    }

    @Test public void displaySizeCannotReportAnUnconfirmedWriteOrApplyAfterRevocation() {
        var larger = new AlphaHeadlessDeviceActionClient.SystemTextSizeOperation("larger", null);
        var value = new java.util.concurrent.atomic.AtomicInteger(100);
        var active = new AtomicBoolean(true);
        var result = AlphaHeadlessDeviceActionClient.applyTextSize(larger, active::get, value::get,
            next -> { value.set(next); return true; });
        assertTrue(result.ok());
        assertEquals(115, result.percent());
        assertFalse(AlphaHeadlessDeviceActionClient.applyTextSize(larger, active::get, () -> {
            active.set(false);
            return 115;
        }, next -> { throw new AssertionError("Revoked turn wrote a preference"); }).ok());
        for (boolean stored : List.of(true, false)) {
            org.junit.Assert.assertThrows(AlphaDisplayRequest.Unconfirmed.class, () ->
                AlphaHeadlessDeviceActionClient.applyTextSize(larger, () -> true, value::get, next -> stored));
        }
        assertEquals(150, AlphaHeadlessDeviceActionClient.applyTextSize(larger, () -> true,
            () -> 150, next -> { throw new AssertionError("No write at bound"); }).percent());
    }

    @Test public void negotiatedDisplayProposalRequiresItsOwnerAndReportsOnlyVerifiedApplication() throws Exception {
        for (boolean partial : List.of(false, true)) {
            var exec = new FakeDeviceActionExecutor();
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor);
            String capability = "system.controls.v1";
            assertTrue(client.computeNegotiatedCapabilities(Set.of(capability)).isEmpty());
            exec.display = true;
            exec.installedApps.clear();
            assertTrue(client.computeNegotiatedCapabilities(Set.of("files.browser.v1")).isEmpty());
            assertEquals(List.of(capability), client.computeNegotiatedCapabilities(Set.of(capability)));
            var calls = new ArrayList<RecordedRpc>();
            var pending = proposalJson("prop-display", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending",
                "2026-12-09T19:00:00Z", new JSONObject().put("type", "system_text_size").put("change", "larger"));
            var rpc = approveRpcWithCaps(calls, pending, new String[] {capability});
            var decision = new AtomicReference<Consumer<Boolean>>();
            exec.partial = partial;
            var deferred = client.pollAndReviewPendingProposals(rpc, 5L, (title, detail, approve, cancel, choose) -> {
                assertTrue(title.contains("Alpha text"));
                decision.set(choose);
            });
            assertTrue(exec.events.isEmpty());
            assertNotNull(decision.get());
            decision.get().accept(true);
            assertEquals(partial ? AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN :
                AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, deferred.get(0).get(5, TimeUnit.SECONDS));
            assertEquals(List.of("size:5"), exec.events);
            JSONObject receipt = lastReceipt(calls);
            assertEquals(partial ? "unknown" : "applied", receipt.getString("outcome"));
            if (partial) assertFalse(receipt.has("result"));
            else assertEquals(115, receipt.getJSONObject("result").getInt("percent"));
        }
    }

    @Test public void eightyFiveTextSizeRecoversOnExplicitAllowlistedPercentWhileRejectingRelativeSteps() {
        var larger = new AlphaHeadlessDeviceActionClient.SystemTextSizeOperation("larger", null);
        var smaller = new AlphaHeadlessDeviceActionClient.SystemTextSizeOperation("smaller", null);
        assertEquals(0, AlphaHeadlessDeviceActionClient.nextTextSize(0, larger));
        assertEquals(0, AlphaHeadlessDeviceActionClient.nextTextSize(0, smaller));
        assertEquals(0, AlphaHeadlessDeviceActionClient.nextTextSize(85, larger));
        assertEquals(0, AlphaHeadlessDeviceActionClient.nextTextSize(85, smaller));
        assertEquals(0, AlphaHeadlessDeviceActionClient.nextTextSize(0,
            new AlphaHeadlessDeviceActionClient.SystemTextSizeOperation(null, 88)));
        for (int allowed : new int[] {75, 100, 115, 130, 150}) {
            assertEquals(0, AlphaHeadlessDeviceActionClient.nextTextSize(0,
                new AlphaHeadlessDeviceActionClient.SystemTextSizeOperation(null, allowed)));
            assertEquals(allowed, AlphaHeadlessDeviceActionClient.nextTextSize(85,
                new AlphaHeadlessDeviceActionClient.SystemTextSizeOperation(null, allowed)));
        }

        assertFalse(AlphaHeadlessDeviceActionClient.applyTextSize(
            new AlphaHeadlessDeviceActionClient.SystemTextSizeOperation(null, 100),
            () -> true, () -> 0, next -> { throw new AssertionError("Unreadable scale was overwritten"); }).ok());
        var stored = new java.util.concurrent.atomic.AtomicInteger(85);
        var recovered = AlphaHeadlessDeviceActionClient.applyTextSize(
            new AlphaHeadlessDeviceActionClient.SystemTextSizeOperation(null, 100),
            () -> true,
            stored::get,
            next -> {
                stored.set(next);
                return true;
            }
        );
        assertTrue(recovered.ok());
        assertEquals(100, recovered.percent());

        var stuck = new java.util.concurrent.atomic.AtomicInteger(85);
        org.junit.Assert.assertThrows(AlphaDisplayRequest.Unconfirmed.class, () ->
            AlphaHeadlessDeviceActionClient.applyTextSize(
                new AlphaHeadlessDeviceActionClient.SystemTextSizeOperation(null, 100),
                () -> true,
                stuck::get,
                next -> true
            ));
    }

    @Test public void directDisplayExecutionBlocksApproveAndClaimWhenStaleOrAskFirstChangesBeforeDecision() throws Exception {
        for (String scenario : List.of("expired", "askFirstEnabled", "left", "live")) {
            var exec = new FakeDeviceActionExecutor();
            exec.display = true;
            var askFirst = new AtomicBoolean(false);
            var queued = new ArrayList<Runnable>();
            var deferredExecutor = new java.util.concurrent.AbstractExecutorService() {
                @Override public void shutdown() {}
                @Override public List<Runnable> shutdownNow() { return List.of(); }
                @Override public boolean isShutdown() { return false; }
                @Override public boolean isTerminated() { return false; }
                @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
                @Override public void execute(Runnable command) { queued.add(command); }
            };
            var client = new AlphaHeadlessDeviceActionClient(
                slot -> TEST_KEY,
                query -> null,
                exec,
                deferredExecutor,
                askFirst::get
            );
            var calls = new ArrayList<RecordedRpc>();
            var pending = proposalJson(
                "prop-direct-display-" + scenario,
                TEST_DIGEST,
                TEST_ENROLLMENT_ID,
                "pending",
                "2026-12-09T19:00:00Z",
                new JSONObject().put("type", "system_text_size").put("percent", 115)
            );
            pending.getJSONObject("payload").put("requestMessageId", "display-message");
            var reply = new AlphaFilesReply("display-message", Map.of(pending.getString("id"), AlphaFilesReply.Authority.DIRECT));
            var visible = new AtomicBoolean(true);
            var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(reply, AlphaFilesReply.Mode.TYPED,
                visible::get, () -> true, null, ignored -> {});
            var rpc = approveRpcWithCaps(calls, pending, new String[] {"system.controls.v1"});
            var deferred = client.pollAndReviewPendingProposals(rpc, 5L, (id, kind, title, detail, approve, cancel, choose) -> {
                throw new AssertionError("Direct execution should not prompt reviewer");
            }, turn);
            assertEquals(1, queued.size());
            if ("expired".equals(scenario)) {
                exec.fixedNow = Instant.parse("2026-12-09T19:00:01Z");
            } else if ("askFirstEnabled".equals(scenario)) {
                askFirst.set(true);
            } else if ("left".equals(scenario)) {
                visible.set(false);
            }
            queued.remove(0).run();
            var outcome = deferred.get(0).get(5, TimeUnit.SECONDS);
            if ("live".equals(scenario)) {
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, outcome);
                assertEquals(List.of("size:5"), exec.events);
                assertEquals("applied", lastReceipt(calls).getString("outcome"));
            } else {
                assertEquals(scenario, AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNREVIEWED, outcome);
                assertTrue(scenario, exec.events.isEmpty());
                assertFalse(scenario, calls.stream().anyMatch(call -> call.path().endsWith("/decision")));
                assertFalse(scenario, calls.stream().anyMatch(call -> call.path().endsWith("/claim")));
            }
        }
    }

    @Test public void computeNegotiatedCapabilitiesGatesByInstalledSignedApps() {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        exec.installedApps.clear();
        exec.installedApps.add("phone");
        exec.installedApps.add("calendar");
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            exec,
            testExecutor
        );
        Set<String> offered = new LinkedHashSet<>(List.of(
            "sms.compose.v1", "sms.compose.v2", "phone.keypad.v1", "phone.dial.v1",
            "contacts.lookup.v1", "views.telephony.v1", "calls.recent-read.v1",
            "contacts.show.v1", "contacts.draft.v1", "contacts.write.v1",
            "calendar.draft.v1", "calendar.day-read.v1", "phone.call.v1"
        ));
        List<String> negotiated = client.computeNegotiatedCapabilities(offered);
        assertEquals(List.of(
            "phone.keypad.v1", "phone.dial.v1", "contacts.lookup.v1",
            "calls.recent-read.v1", "views.telephony.v1",
            "calendar.draft.v1", "calendar.day-read.v1"
        ), negotiated);
    }

    @Test public void smsComposeProposalNeverAutoApprovesAndExecutesDraftOnlyAfterExplicitOwnerApproval() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<RecordedRpc> calls = new ArrayList<>();
        String proposalId = "prop-taco-1";
        JSONObject proposalObj = proposalJson(
            proposalId,
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            Instant.now().plusSeconds(300).toString(),
            new JSONObject()
                .put("type", "sms_compose")
                .put("target", new JSONObject().put("kind", "contact").put("query", "Alex"))
                .put("body", "Taco night at 7?")
                .put("draft", true)
        );

        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
            calls.add(new RecordedRpc(method, path, text, new LinkedHashMap<>(headers)));
            try {
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson("sms.compose.v1", "sms.compose.v2"));
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return okJson(contextJson());
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    return okJson(new JSONObject().put("proposals", new JSONArray().put(proposalObj)));
                }
                if ("POST".equals(method) && path.endsWith("/decision")) {
                    return okJson(new JSONObject().put("digest", TEST_DIGEST));
                }
                if ("POST".equals(method) && path.endsWith("/claim")) {
                    return okJson(new JSONObject()
                        .put("digest", TEST_DIGEST)
                        .put("proposal", new JSONObject()
                            .put("execution", new JSONObject().put("attemptId", "attempt-42"))));
                }
                if ("POST".equals(method) && path.endsWith("/receipt")) {
                    return okJson(new JSONObject().put("digest", TEST_DIGEST));
                }
                return statusJson(404, new JSONObject());
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };

        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> "Alex".equals(query)
                ? new AlphaHeadlessDeviceActionClient.ResolvedContact("Alex Rivera", "+15550101234", false)
                : null,
            launcher,
            testExecutor
        );

        AtomicReference<String> capturedTitle = new AtomicReference<>();
        AtomicReference<String> capturedDetail = new AtomicReference<>();
        AtomicReference<String> capturedApprove = new AtomicReference<>();
        AtomicReference<String> capturedCancel = new AtomicReference<>();
        AtomicReference<Consumer<Boolean>> capturedCallback = new AtomicReference<>();

        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> pending =
            client.pollAndReviewPendingProposals(rpc, 1L, (title, detail, approveLabel, cancelLabel, choose) -> {
                capturedTitle.set(title);
                capturedDetail.set(detail);
                capturedApprove.set(approveLabel);
                capturedCancel.set(cancelLabel);
                capturedCallback.set(choose);
            });

        assertEquals(1, pending.size());
        assertFalse(pending.get(0).isDone());
        assertEquals("Open text message draft?", capturedTitle.get());
        assertEquals("To: Alex Rivera (+15550101234)\n\nTaco night at 7?", capturedDetail.get());
        assertEquals("Open draft", capturedApprove.get());
        assertEquals("Cancel", capturedCancel.get());
        assertTrue(launcher.opened.isEmpty());
        assertEquals(3, calls.size());

        capturedCallback.get().accept(true);
        AlphaHeadlessDeviceActionClient.ExecutionOutcome outcome = pending.get(0).get(5, TimeUnit.SECONDS);
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, outcome);
        assertEquals(List.of("+15550101234|Alex Rivera|Taco night at 7?"), launcher.opened);

        assertEquals(6, calls.size());
        RecordedRpc decisionCall = calls.get(3);
        assertEquals("/api/client-devices/proposals/" + proposalId + "/decision", decisionCall.path());
        JSONObject decisionBody = new JSONObject(decisionCall.body());
        assertEquals(TEST_DIGEST, decisionBody.getString("digest"));
        assertEquals("approve", decisionBody.getString("decision"));

        RecordedRpc claimCall = calls.get(4);
        assertEquals("/api/client-devices/proposals/" + proposalId + "/claim", claimCall.path());
        assertEquals(TEST_DIGEST, new JSONObject(claimCall.body()).getString("digest"));

        RecordedRpc receiptCall = calls.get(5);
        assertEquals("/api/client-devices/proposals/" + proposalId + "/receipt", receiptCall.path());
        JSONObject receiptBody = new JSONObject(receiptCall.body());
        assertEquals(TEST_DIGEST, receiptBody.getString("digest"));
        assertEquals("attempt-42", receiptBody.getString("attemptId"));
        JSONObject receipt = receiptBody.getJSONObject("receipt");
        assertEquals("applied", receipt.getString("outcome"));
        assertEquals(proposalId, receipt.getString("operationId"));
        assertEquals("sms-compose", receipt.getJSONObject("result").getString("kind"));
        assertEquals("drafted", receipt.getJSONObject("result").getString("status"));

        assertEquals(
            "alpha://messages/compose?to=%2B15550101234&name=Alex%20Rivera&body=Taco%20night%20at%207%3F",
            AlphaHeadlessDeviceActionClient.buildMessagesComposeUri("+15550101234", "Alex Rivera", "Taco night at 7?")
        );
    }

    @Test public void ownerCancellingSmsComposeProposalRejectsWithoutClaimOrLaunch() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<RecordedRpc> calls = new ArrayList<>();
        String proposalId = "prop-cancel-1";
        JSONObject proposalObj = proposalJson(
            proposalId,
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            Instant.now().plusSeconds(300).toString(),
            new JSONObject()
                .put("type", "sms_compose")
                .put("query", "Alex")
                .put("body", "Bring salsa")
        );

        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
            calls.add(new RecordedRpc(method, path, text, new LinkedHashMap<>(headers)));
            try {
                if (AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson("sms.compose.v1", "sms.compose.v2"));
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return okJson(contextJson());
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    return okJson(new JSONObject().put("proposals", new JSONArray().put(proposalObj)));
                }
                if (path.endsWith("/decision")) {
                    return okJson(new JSONObject().put("digest", TEST_DIGEST));
                }
                return statusJson(500, new JSONObject());
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };

        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> new AlphaHeadlessDeviceActionClient.ResolvedContact("Alex", "+15550101234", false),
            launcher,
            testExecutor
        );

        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> pending =
            client.pollAndReviewPendingProposals(rpc, 1L, (title, detail, approveLabel, cancelLabel, choose) ->
                choose.accept(false)
            );
        assertEquals(1, pending.size());
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER, pending.get(0).get(5, TimeUnit.SECONDS));
        assertTrue(launcher.opened.isEmpty());
        assertEquals(4, calls.size());
        RecordedRpc decisionCall = calls.get(3);
        assertEquals("/api/client-devices/proposals/" + proposalId + "/decision", decisionCall.path());
        assertEquals("reject", new JSONObject(decisionCall.body()).getString("decision"));
    }

    @Test public void closedSheetLeavesTwoPendingSmsProposalsUndecidedAndRetriesThemOnNextPoll() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<RecordedRpc> calls = new ArrayList<>();
        JSONArray proposals = new JSONArray();
        for (String id : List.of("prop-closed-1", "prop-closed-2")) {
            proposals.put(proposalJson(
                id,
                TEST_DIGEST,
                TEST_ENROLLMENT_ID,
                "pending",
                Instant.now().plusSeconds(300).toString(),
                new JSONObject().put("type", "sms_compose").put("query", "Alex").put("body", "Bring salsa")
            ));
        }
        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            calls.add(new RecordedRpc(method, path, body == null ? "" : new String(body, StandardCharsets.UTF_8), headers));
            try {
                if (AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson("sms.compose.v1", "sms.compose.v2"));
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return okJson(contextJson());
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    return okJson(new JSONObject().put("proposals", proposals));
                }
                return okJson(new JSONObject().put("digest", TEST_DIGEST));
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> new AlphaHeadlessDeviceActionClient.ResolvedContact("Alex", "+15550101234", false),
            launcher,
            testExecutor
        );
        List<String> presented = new ArrayList<>();
        AlphaHeadlessDeviceActionClient.ProposalReviewer closedSheet = (title, detail, approveLabel, cancelLabel, choose) -> {
            presented.add(detail);
            choose.accept(null);
        };

        for (int poll = 0; poll < 2; poll++) {
            List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> pending =
                client.pollAndReviewPendingProposals(rpc, 1L, closedSheet);
            assertEquals(2, pending.size());
            for (CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome> outcome : pending) {
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNREVIEWED, outcome.get(5, TimeUnit.SECONDS));
            }
        }
        assertEquals(4, presented.size());
        assertTrue(launcher.opened.isEmpty());
        assertTrue(calls.stream().noneMatch(call -> call.path().endsWith("/decision") || call.path().endsWith("/claim")));
    }

    @Test public void smsComposeOpenOnlyConversationUsesOpenedReceiptStatus() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<RecordedRpc> calls = new ArrayList<>();
        String proposalId = "prop-open-only";
        JSONObject proposalObj = proposalJson(
            proposalId,
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            Instant.now().plusSeconds(300).toString(),
            new JSONObject()
                .put("type", "sms_compose")
                .put("target", new JSONObject().put("kind", "number").put("number", "+15550199999"))
                .put("draft", true)
        );

        AlphaHeadlessDeviceActionClient.Rpc rpc = standardApproveRpc(calls, proposalObj);
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            launcher,
            testExecutor
        );

        AtomicReference<String> approveText = new AtomicReference<>();
        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> pending =
            client.pollAndReviewPendingProposals(rpc, 1L, (title, detail, approveLabel, cancelLabel, choose) -> {
                approveText.set(approveLabel);
                choose.accept(true);
            });
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, pending.get(0).get(5, TimeUnit.SECONDS));
        assertEquals("Open Messages", approveText.get());
        assertEquals(List.of("+15550199999|+15550199999|"), launcher.opened);

        RecordedRpc receiptCall = calls.get(calls.size() - 1);
        JSONObject receipt = new JSONObject(receiptCall.body()).getJSONObject("receipt");
        assertEquals("applied", receipt.getString("outcome"));
        assertEquals("opened", receipt.getJSONObject("result").getString("status"));
    }

    @Test public void smsComposeMissingContactReportsNotFoundReceiptWithoutLaunching() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<RecordedRpc> calls = new ArrayList<>();
        String proposalId = "prop-missing-contact";
        JSONObject proposalObj = proposalJson(
            proposalId,
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            Instant.now().plusSeconds(300).toString(),
            new JSONObject()
                .put("type", "sms_compose")
                .put("target", new JSONObject().put("kind", "contact").put("query", "Nobody"))
                .put("body", "Hello")
        );

        AlphaHeadlessDeviceActionClient.Rpc rpc = standardApproveRpc(calls, proposalObj);
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            launcher,
            testExecutor
        );

        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> pending =
            client.pollAndReviewPendingProposals(rpc, 1L, (title, detail, approveLabel, cancelLabel, choose) ->
                choose.accept(true)
            );
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.NOT_FOUND, pending.get(0).get(5, TimeUnit.SECONDS));
        assertTrue(launcher.opened.isEmpty());

        JSONObject receipt = new JSONObject(calls.get(calls.size() - 1).body()).getJSONObject("receipt");
        assertEquals("failed", receipt.getString("outcome"));
        assertEquals(proposalId, receipt.getString("operationId"));
        assertEquals("not-found", receipt.getJSONObject("result").getString("status"));
    }

    @Test public void smsComposeAmbiguousContactFailsClosedWithoutLaunching() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<RecordedRpc> calls = new ArrayList<>();
        String proposalId = "prop-ambiguous";
        JSONObject proposalObj = proposalJson(
            proposalId,
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            Instant.now().plusSeconds(300).toString(),
            new JSONObject()
                .put("type", "sms_compose")
                .put("target", new JSONObject().put("kind", "contact").put("query", "Alex"))
                .put("body", "See you at 7")
        );

        AlphaHeadlessDeviceActionClient.Rpc rpc = standardApproveRpc(calls, proposalObj);
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> new AlphaHeadlessDeviceActionClient.ResolvedContact("", "", true),
            launcher,
            testExecutor
        );

        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> pending =
            client.pollAndReviewPendingProposals(rpc, 1L, (title, detail, approveLabel, cancelLabel, choose) ->
                choose.accept(true)
            );
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.AMBIGUOUS, pending.get(0).get(5, TimeUnit.SECONDS));
        assertTrue(launcher.opened.isEmpty());

        JSONObject receipt = new JSONObject(calls.get(calls.size() - 1).body()).getJSONObject("receipt");
        assertEquals("failed", receipt.getString("outcome"));
        assertEquals(AlphaHeadlessDeviceActionClient.NOT_DISPATCHED_CODE, receipt.getString("code"));
        assertFalse(receipt.has("result"));
    }

    @Test public void parsePendingSmsProposalsFiltersExpiredNonPendingAndWrongEnrollment() throws Exception {
        Instant now = Instant.parse("2026-12-09T18:00:00Z");
        JSONObject validOp = new JSONObject()
            .put("type", "sms_compose")
            .put("query", "Alex")
            .put("body", "Hi");
        JSONArray array = new JSONArray()
            .put(proposalJson("p-approved", TEST_DIGEST, TEST_ENROLLMENT_ID, "approved", "2026-12-09T19:00:00Z", validOp))
            .put(proposalJson("p-expired", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T17:59:00Z", validOp))
            .put(proposalJson("p-other-enroll", TEST_DIGEST, "other-enroll", "pending", "2026-12-09T19:00:00Z", validOp))
            .put(proposalJson("p-bad-digest", "not-hex", TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z", validOp))
            .put(proposalJson("p-sms-send", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z",
                new JSONObject().put("type", "sms_send").put("body", "Blocked")))
            .put(proposalJson("p-valid", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z", validOp));

        List<AlphaHeadlessDeviceActionClient.PendingSmsProposal> parsed =
            AlphaHeadlessDeviceActionClient.parsePendingSmsProposals(array, TEST_ENROLLMENT_ID, now);
        assertEquals(1, parsed.size());
        assertEquals("p-valid", parsed.get(0).id());
        assertEquals("Alex", parsed.get(0).operation().targetValue());
        assertEquals("Hi", parsed.get(0).operation().body());
    }

    // spec/app/phone/index.md, "A number handed to Phone opens the keypad with it filled in, and never dials"
    @Test public void phoneOperationsDistinguishAnEmptyKeypadFromAnInvalidOrConflictingTarget() throws Exception {
        var blank = new JSONObject().put("type", "phone_keypad");
        assertEquals(new AlphaHeadlessDeviceActionClient.PhoneKeypadOperation(null),
            AlphaHeadlessDeviceActionClient.parseDeviceOperation(blank));
        for (Object bad : List.of(JSONObject.NULL, 123, "", "555;ext=123", "555/123", "555+123", "1".repeat(21))) {
            assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
                new JSONObject().put("type", "phone_keypad").put("number", bad)));
            assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
                new JSONObject().put("type", "phone_dial")
                    .put("target", new JSONObject().put("kind", "number").put("number", bad))));
        }
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "phone_dial")
                .put("target", new JSONObject().put("kind", "contact").put("query", "Alex").put("number", "5550101"))));
        assertNull(AlphaHeadlessDeviceActionClient.normalizePhoneNumber("Alice 42"));
    }

    @Test public void aReviewedContactWithAnExtensionCannotOpenAnyDialer() throws Exception {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> new AlphaHeadlessDeviceActionClient.ResolvedContact("Alex", "555-0101 ext. 23", false),
            exec, testExecutor);
        List<RecordedRpc> calls = new ArrayList<>();
        JSONObject proposal = proposalJson("prop-dial-extension", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending",
            "2026-12-09T19:00:00Z", new JSONObject().put("type", "phone_dial")
                .put("target", new JSONObject().put("kind", "contact").put("query", "Alex")));
        var futures = client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(calls, proposal),
            1L, (title, detail, approve, cancel, choose) -> choose.accept(true));
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.NOT_FOUND, futures.get(0).get(5, TimeUnit.SECONDS));
        assertTrue(exec.events.isEmpty());
        assertEquals("failed", lastReceipt(calls).getString("outcome"));
    }

    // spec/app/phone/index.md, "A number handed to Phone opens the keypad with it filled in, and never dials"
    @Test public void phoneReceiptsRequireTheExpectedKeypadAndLiveOwnerWithoutRetryingOnTheSystemDialer() throws Exception {
        String prefill = "{\"view\":\"phone\",\"action\":\"dial_prefill\"}";
        String blank = "{\"view\":\"phone\"}";
        for (String scenario : List.of("blank", "refused", "wrong", "timeout", "stale", "contradictory", "empty", "broken", "other")) {
            var exec = new FakeDeviceActionExecutor();
            boolean dial = Set.of("refused", "timeout", "wrong", "empty").contains(scenario);
            exec.phoneReply = switch (scenario) {
                case "refused" -> new ActionOpenReceipt(false, null, "NotReady");
                case "timeout" -> new ActionOpenReceipt(false, null, "Timeout");
                case "stale" -> new ActionOpenReceipt(false, null, "Stale");
                case "contradictory" -> new ActionOpenReceipt(true, prefill, "NotReady");
                case "empty" -> new ActionOpenReceipt(true, null, null);
                case "broken" -> new ActionOpenReceipt(true, "{", null);
                case "other" -> new ActionOpenReceipt(true, "{\"view\":\"notes\",\"action\":\"dial_prefill\"}", null);
                default -> new ActionOpenReceipt(true, blank, null);
            };
            var operation = new JSONObject().put("type", dial ? "phone_dial" : "phone_keypad");
            if (dial) operation.put("target", new JSONObject().put("kind", "number").put("number", "5550101"));
            else if (!scenario.equals("blank")) operation.put("number", "5550101");
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor);
            List<RecordedRpc> calls = new ArrayList<>();
            JSONObject proposal = proposalJson("phone-" + scenario, TEST_DIGEST, TEST_ENROLLMENT_ID, "pending",
                "2026-12-09T19:00:00Z", operation);
            var result = client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(calls, proposal), 7L,
                (title, detail, approve, cancel, choose) -> choose.accept(true)).get(0).get(5, TimeUnit.SECONDS);
            assertEquals(7L, exec.requestedPhoneEpoch);
            assertFalse(Thread.currentThread() == exec.phoneWorker);
            assertEquals(1, exec.events.size());
            assertFalse(exec.events.get(0).startsWith("system:"));
            assertEquals(1L, calls.stream().filter(call -> call.path().endsWith("/receipt")).count());
            JSONObject receipt = lastReceipt(calls);
            assertFalse(receipt.toString().contains("5550101"));
            if ("blank".equals(scenario)) {
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, result);
                assertEquals("opened", receipt.getJSONObject("result").getString("status"));
            } else if ("refused".equals(scenario)) {
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE, result);
                assertEquals("failed", receipt.getString("outcome"));
                assertEquals("unavailable", receipt.getJSONObject("result").getString("status"));
            } else {
                assertEquals(scenario, AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN, result);
                assertEquals("unknown", receipt.getString("outcome"));
                assertFalse(receipt.has("result"));
            }
        }
    }

    @Test public void onlyAnAbsentPhoneCanHandOffAnExplicitDialToAndroid() {
        var exec = new FakeDeviceActionExecutor();
        exec.installedPhone = null;
        assertEquals(PhoneOpen.UNAVAILABLE, exec.openPhone("5550101", false, 7L));
        assertEquals(PhoneOpen.UNAVAILABLE, exec.openPhone(null, true, 7L));
        var handoff = exec.openPhone("5550101", true, 7L);
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, handoff.outcome());
        assertEquals("android.intent.action.DIAL", handoff.handler());
        assertEquals(List.of("system:5550101"), exec.events);

        var live = new AtomicBoolean(true);
        var result = PhoneOpen.dispatch("installed", null, false, live::get, () -> {
            live.set(false);
            return new ActionOpenReceipt(true, "{\"view\":\"phone\"}", null);
        }, () -> { throw new AssertionError(); });
        assertEquals(PhoneOpen.UNKNOWN, result);
        assertEquals(PhoneOpen.UNAVAILABLE, PhoneOpen.dispatch("installed", "5550101", true,
            () -> true, () -> null, () -> { throw new AssertionError(); }));
        assertEquals(PhoneOpen.UNAVAILABLE, PhoneOpen.dispatch(null, "5550101", true,
            live::get, () -> { throw new AssertionError(); }, () -> { throw new AssertionError(); }));
    }

    @Test public void phoneKeypadAndPhoneDialRequireOwnerReviewAndProduceQuintValidReceipts() throws Exception {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> "Alex".equals(query)
                ? new AlphaHeadlessDeviceActionClient.ResolvedContact("Alex Rivera", "+15550101234", false)
                : null,
            exec,
            testExecutor
        );

        List<RecordedRpc> keypadCalls = new ArrayList<>();
        JSONObject keypadProp = proposalJson(
            "prop-keypad",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "phone_keypad").put("number", "+15550101234")
        );
        AlphaHeadlessDeviceActionClient.Rpc keypadRpc = fullCapabilitiesApproveRpc(keypadCalls, keypadProp);
        AtomicReference<Consumer<Boolean>> keypadChoice = new AtomicReference<>();
        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> keypadFutures =
            client.pollAndReviewPendingProposals(keypadRpc, 1L, (title, detail, approve, cancel, choose) -> {
                assertEquals("Open phone keypad?", title);
                assertTrue(detail.contains("+15550101234"));
                keypadChoice.set(choose);
            });
        assertTrue(exec.events.isEmpty());
        keypadChoice.get().accept(true);
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, keypadFutures.get(0).get(5, TimeUnit.SECONDS));
        assertEquals(List.of("keypad:+15550101234"), exec.events);
        JSONObject keypadReceipt = lastReceipt(keypadCalls);
        assertEquals("applied", keypadReceipt.getString("outcome"));
        assertEquals("phone-keypad", keypadReceipt.getJSONObject("result").getString("kind"));
        assertEquals("opened", keypadReceipt.getJSONObject("result").getString("status"));

        List<RecordedRpc> dialCalls = new ArrayList<>();
        JSONObject dialContactProp = proposalJson(
            "prop-dial-contact",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject()
                .put("type", "phone_dial")
                .put("target", new JSONObject().put("kind", "contact").put("query", "Alex"))
        );
        AtomicReference<String> dialDetail = new AtomicReference<>();
        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> dialFutures =
            client.pollAndReviewPendingProposals(
                fullCapabilitiesApproveRpc(dialCalls, dialContactProp),
                1L,
                (title, detail, approve, cancel, choose) -> {
                    assertEquals("Open dialer?", title);
                    dialDetail.set(detail);
                    choose.accept(true);
                }
            );
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, dialFutures.get(0).get(5, TimeUnit.SECONDS));
        assertTrue(dialDetail.get().contains("Alex Rivera (+15550101234)"));
        assertTrue(dialDetail.get().contains("No call will be placed automatically"));
        JSONObject dialResult = lastReceipt(dialCalls).getJSONObject("result");
        assertEquals("phone-dial", dialResult.getString("kind"));
        assertEquals("handed-off", dialResult.getString("status"));
        assertEquals("ai.alphacompute.native.phone", dialResult.getString("handler"));
        assertTrue(dialResult.getBoolean("contact"));

        List<RecordedRpc> dialMissingCalls = new ArrayList<>();
        JSONObject dialMissingProp = proposalJson(
            "prop-dial-missing",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject()
                .put("type", "phone_dial")
                .put("target", new JSONObject().put("kind", "contact").put("query", "Ghost"))
        );
        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> missingFutures =
            client.pollAndReviewPendingProposals(
                fullCapabilitiesApproveRpc(dialMissingCalls, dialMissingProp),
                1L,
                (t, d, a, c, choose) -> choose.accept(true)
            );
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.NOT_FOUND, missingFutures.get(0).get(5, TimeUnit.SECONDS));
        JSONObject missingReceipt = lastReceipt(dialMissingCalls);
        assertEquals("failed", missingReceipt.getString("outcome"));
        JSONObject missingResult = missingReceipt.getJSONObject("result");
        assertEquals("failed", missingResult.getString("status"));
        assertTrue(missingResult.isNull("handler"));
        assertTrue(missingResult.getBoolean("contact"));

        List<RecordedRpc> dialNumberCalls = new ArrayList<>();
        JSONObject dialNumProp = proposalJson(
            "prop-dial-number",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject()
                .put("type", "phone_dial")
                .put("target", new JSONObject().put("kind", "number").put("number", "+15550109999"))
        );
        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> numFutures =
            client.pollAndReviewPendingProposals(
                fullCapabilitiesApproveRpc(dialNumberCalls, dialNumProp),
                1L,
                (t, d, a, c, choose) -> choose.accept(true)
            );
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, numFutures.get(0).get(5, TimeUnit.SECONDS));
        assertFalse(lastReceipt(dialNumberCalls).getJSONObject("result").getBoolean("contact"));
    }

    @Test public void openViewExecutesAfterReviewAndOmitsResultField() throws Exception {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            exec,
            testExecutor
        );
        List<RecordedRpc> calls = new ArrayList<>();
        JSONObject prop = proposalJson(
            "prop-view-phone",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "open_view").put("view", "phone")
        );
        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> futures =
            client.pollAndReviewPendingProposals(
                fullCapabilitiesApproveRpc(calls, prop),
                1L,
                (title, detail, approve, cancel, choose) -> {
                    assertEquals("Open Phone?", title);
                    choose.accept(true);
                }
            );
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, futures.get(0).get(5, TimeUnit.SECONDS));
        assertEquals(List.of("view:phone"), exec.events);
        JSONObject receipt = lastReceipt(calls);
        assertEquals("applied", receipt.getString("outcome"));
        assertEquals("prop-view-phone", receipt.getString("operationId"));
        assertFalse(receipt.has("result"));
    }

    @Test public void callsReadRecentSortsDescendingFiltersMissedOnlyAndFailsClosedOnDenied() throws Exception {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        exec.callsResult = AlphaHeadlessDeviceActionClient.CallsReadResult.read(
            "2026-12-09 10:00",
            List.of(
                new AlphaHeadlessDeviceActionClient.RecentCallItem("missed", "Alex", "(555) 010-1234", 1_700_000_000_000L, "2026-12-09 09:00", 0),
                new AlphaHeadlessDeviceActionClient.RecentCallItem("incoming", "Sam", "+15550109999", 1_700_000_200_000L, "2026-12-09 09:03", 45),
                new AlphaHeadlessDeviceActionClient.RecentCallItem("rejected", " ", "bad", 1_700_000_500_000L, "2026-12-09 09:08", 0)
            ),
            false
        );
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            exec,
            testExecutor
        );

        List<RecordedRpc> calls = new ArrayList<>();
        JSONObject prop = proposalJson(
            "prop-calls-missed",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "calls_read_recent").put("missedOnly", true).put("window", "today")
        );
        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> futures =
            client.pollAndReviewPendingProposals(
                fullCapabilitiesApproveRpc(calls, prop),
                1L,
                (title, detail, approve, cancel, choose) -> {
                    assertEquals("Share recent call history?", title);
                    assertEquals("Share calls", approve);
                    choose.accept(true);
                }
            );
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, futures.get(0).get(5, TimeUnit.SECONDS));
        JSONObject result = lastReceipt(calls).getJSONObject("result");
        assertEquals("calls-recent", result.getString("kind"));
        assertEquals("read", result.getString("status"));
        assertEquals("2026-12-09 10:00", result.getString("readAt"));
        JSONArray rows = result.getJSONArray("calls");
        assertEquals(2, rows.length());
        assertEquals("rejected", rows.getJSONObject(0).getString("direction"));
        assertTrue(rows.getJSONObject(0).isNull("name"));
        assertTrue(rows.getJSONObject(0).isNull("number"));
        assertEquals("missed", rows.getJSONObject(1).getString("direction"));
        assertEquals("5550101234", rows.getJSONObject(1).getString("number"));
        assertTrue(rows.getJSONObject(0).getLong("date") >= rows.getJSONObject(1).getLong("date"));

        exec.callsResult = AlphaHeadlessDeviceActionClient.CallsReadResult.denied();
        List<RecordedRpc> deniedCalls = new ArrayList<>();
        JSONObject deniedProp = proposalJson(
            "prop-calls-denied",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "calls_read_recent")
        );
        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> deniedFutures =
            client.pollAndReviewPendingProposals(
                fullCapabilitiesApproveRpc(deniedCalls, deniedProp),
                1L,
                (t, d, a, c, choose) -> choose.accept(true)
            );
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE, deniedFutures.get(0).get(5, TimeUnit.SECONDS));
        JSONObject deniedReceipt = lastReceipt(deniedCalls);
        assertEquals("failed", deniedReceipt.getString("outcome"));
        assertEquals("denied", deniedReceipt.getJSONObject("result").getString("status"));
    }

    @Test public void messagesReadRecentAndSmsLatestSenderProduceQuintValidReceipts() throws Exception {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        exec.messagesResult = AlphaHeadlessDeviceActionClient.MessagesReadResult.read(
            "2026-12-09 10:00",
            "2026-12-09 00:00",
            List.of(new AlphaHeadlessDeviceActionClient.RecentConversationItem(
                "Alex\u202E Rivera",
                List.of(new AlphaHeadlessDeviceActionClient.RecentTextItem("in", "2026-12-09 09:50", true, "Lunch?\u0007")),
                false
            )),
            false
        );
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            exec,
            testExecutor
        );

        List<RecordedRpc> msgCalls = new ArrayList<>();
        JSONObject msgProp = proposalJson(
            "prop-msgs-1",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "messages_read_recent").put("window", "today").put("unreadOnly", true)
        );
        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> msgFutures =
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(msgCalls, msgProp), 1L, (t, d, a, c, ch) -> ch.accept(true));
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, msgFutures.get(0).get(5, TimeUnit.SECONDS));
        JSONObject msgRes = lastReceipt(msgCalls).getJSONObject("result");
        assertEquals("messages-recent", msgRes.getString("kind"));
        assertEquals("read", msgRes.getString("status"));
        JSONObject conv0 = msgRes.getJSONArray("conversations").getJSONObject(0);
        assertEquals("Alex Rivera", conv0.getString("participant"));
        assertEquals("Lunch?", conv0.getJSONArray("texts").getJSONObject(0).getString("body"));

        exec.messagesResult = AlphaHeadlessDeviceActionClient.MessagesReadResult.notFound();
        List<RecordedRpc> nfCalls = new ArrayList<>();
        JSONObject nfProp = proposalJson(
            "prop-msgs-nf",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "messages_read_recent").put("window", "week").put("person", "Nobody")
        );
        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> nfFutures =
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(nfCalls, nfProp), 1L, (t, d, a, c, ch) -> ch.accept(true));
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, nfFutures.get(0).get(5, TimeUnit.SECONDS));
        assertEquals("applied", lastReceipt(nfCalls).getString("outcome"));
        assertEquals("not-found", lastReceipt(nfCalls).getJSONObject("result").getString("status"));

        exec.latestSenderResult = AlphaHeadlessDeviceActionClient.LatestSenderResult.foundEnding("1234");
        List<RecordedRpc> v1Calls = new ArrayList<>();
        JSONObject v1Prop = proposalJson(
            "prop-sender-v1",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "sms_latest_sender")
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(v1Calls, v1Prop), 1L, (t, d, a, c, ch) -> ch.accept(true))
                .get(0).get(5, TimeUnit.SECONDS)
        );
        JSONObject v1Res = lastReceipt(v1Calls).getJSONObject("result");
        assertEquals("found", v1Res.getString("status"));
        assertEquals("1234", v1Res.getString("numberEnding"));
        assertFalse(v1Res.has("address"));

        exec.latestSenderResult = AlphaHeadlessDeviceActionClient.LatestSenderResult.foundAddress("+1 (555) 010-1234", "thread:9");
        List<RecordedRpc> v2Calls = new ArrayList<>();
        JSONObject v2Prop = proposalJson(
            "prop-sender-v2",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "sms_latest_sender").put("includeAddress", true)
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(v2Calls, v2Prop), 1L, (t, d, a, c, ch) -> ch.accept(true))
                .get(0).get(5, TimeUnit.SECONDS)
        );
        JSONObject v2Res = lastReceipt(v2Calls).getJSONObject("result");
        assertEquals("found", v2Res.getString("status"));
        assertEquals("+15550101234", v2Res.getString("address"));
        assertEquals("thread:9", v2Res.getString("threadId"));
        assertFalse(v2Res.has("numberEnding"));

        exec.latestSenderResult = AlphaHeadlessDeviceActionClient.LatestSenderResult.empty();
        List<RecordedRpc> emptyCalls = new ArrayList<>();
        JSONObject emptyProp = proposalJson(
            "prop-sender-empty",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "sms_latest_sender")
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(emptyCalls, emptyProp), 1L, (t, d, a, c, ch) -> ch.accept(true))
                .get(0).get(5, TimeUnit.SECONDS)
        );
        assertEquals("empty", lastReceipt(emptyCalls).getJSONObject("result").getString("status"));
    }

    @Test public void contactShowCreateUpdateAndDeleteRequireExplicitOwnerReview() throws Exception {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            exec,
            testExecutor
        );

        List<RecordedRpc> showCalls = new ArrayList<>();
        JSONObject showProp = proposalJson(
            "prop-c-show",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "contact_show").put("query", "Alex Rivera")
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(showCalls, showProp), 1L, (t, d, a, c, ch) -> ch.accept(true))
                .get(0).get(5, TimeUnit.SECONDS)
        );
        assertEquals("contact-show", lastReceipt(showCalls).getJSONObject("result").getString("kind"));
        assertEquals("shown", lastReceipt(showCalls).getJSONObject("result").getString("status"));

        List<RecordedRpc> createCalls = new ArrayList<>();
        JSONObject createProp = proposalJson(
            "prop-c-create",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject()
                .put("type", "contact_create")
                .put("contact", new JSONObject()
                    .put("displayName", "Jamie Chen")
                    .put("phoneNumbers", new JSONArray().put("+15550107777"))
                    .put("emailAddresses", new JSONArray().put("jamie@example.com")))
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(createCalls, createProp), 1L, (t, d, a, c, ch) -> ch.accept(true))
                .get(0).get(5, TimeUnit.SECONDS)
        );
        assertEquals("contact-draft", lastReceipt(createCalls).getJSONObject("result").getString("kind"));
        assertEquals("opened", lastReceipt(createCalls).getJSONObject("result").getString("status"));

        List<RecordedRpc> updateCalls = new ArrayList<>();
        JSONObject updateProp = proposalJson(
            "prop-c-update",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject()
                .put("type", "contact_update")
                .put("query", "Alex Rivera")
                .put("add", new JSONObject().put("phoneNumbers", new JSONArray().put("+15550108888")))
                .put("remove", new JSONObject().put("emailAddresses", new JSONArray().put("old@example.com")))
        );
        AtomicReference<String> updateDetail = new AtomicReference<>();
        AtomicReference<Consumer<Boolean>> updateChoice = new AtomicReference<>();
        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> updateFutures =
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(updateCalls, updateProp), 1L, (t, d, a, c, ch) -> {
                assertEquals("Update contact?", t);
                assertEquals("Save changes", a);
                updateDetail.set(d);
                updateChoice.set(ch);
            });
        assertFalse(exec.events.contains("contact-update:Alex Rivera"));
        assertTrue(updateDetail.get().contains("+15550108888"));
        assertTrue(updateDetail.get().contains("old@example.com"));
        assertTrue(updateDetail.get().contains("Keep phone: (415) 555-0100"));
        updateChoice.get().accept(true);
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, updateFutures.get(0).get(5, TimeUnit.SECONDS));
        assertEquals("contact-write", lastReceipt(updateCalls).getJSONObject("result").getString("kind"));
        assertEquals("saved", lastReceipt(updateCalls).getJSONObject("result").getString("status"));

        List<RecordedRpc> deleteCancelCalls = new ArrayList<>();
        JSONObject delCancelProp = proposalJson(
            "prop-c-del-cancel",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "contact_delete").put("query", "Old Entry")
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(deleteCancelCalls, delCancelProp), 1L, (t, d, a, c, ch) -> {
                assertEquals("Delete contact?", t);
                assertTrue(d.contains("Permanently delete"));
                ch.accept(false);
            }).get(0).get(5, TimeUnit.SECONDS)
        );
        assertFalse(exec.events.contains("contact-delete:Old Entry"));

        List<RecordedRpc> deleteApproveCalls = new ArrayList<>();
        JSONObject delApproveProp = proposalJson(
            "prop-c-del-ok",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "contact_delete").put("query", "Old Entry")
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(deleteApproveCalls, delApproveProp), 1L, (t, d, a, c, ch) -> ch.accept(true))
                .get(0).get(5, TimeUnit.SECONDS)
        );
        assertEquals("deleted", lastReceipt(deleteApproveCalls).getJSONObject("result").getString("status"));

        // spec/app/contacts/agent.md, "The owner picks the exact number or the one contact, and that one is shown"; spec/app/contacts/agent.md, "A change that would leave the contact as it is is never offered"
        exec.events.clear();
        for (var request : List.of(
            new JSONObject().put("type", "contact_delete").put("query", "Sam"),
            new JSONObject().put("type", "contact_delete").put("query", "Nobody"),
            new JSONObject().put("type", "contact_delete").put("query", "Jones"),
            new JSONObject().put("type", "contact_update").put("query", "Sam")
                .put("remove", new JSONObject().put("phoneNumbers", new JSONArray().put("4155550199")))
        )) {
            boolean offered = request.getString("type").equals("contact_delete") && request.getString("query").equals("Sam");
            JSONObject shown = proposalJson("prop-shown-" + request.getString("type") + request.getString("query"),
                TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z", request);
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(new ArrayList<>(), shown), 1L, (t, d, a, c, ch) -> {
                assertEquals(offered, !a.isEmpty());
                assertEquals(offered, d.contains("Uncle Sam Jones") && d.contains("(415) 555-0100"));
                ch.accept(offered);
            }).get(0).get(5, TimeUnit.SECONDS);
        }
        assertEquals(List.of("contact-delete:Uncle Sam Jones"), exec.events);
    }

    private static JSONObject attachCalendarOrigin(JSONObject proposal) throws Exception {
        JSONObject origin = new JSONObject().put("version", 1).put("conversationId", "chat-a")
            .put("requestId", "request-1").put("inReplyTo", "owner-message");
        proposal.put("agentId", TEST_AGENT_ID).put("requestedBy", TEST_AGENT_ID).put("action", "device_action")
            .put("subjectUserId", TEST_IDENTITY_ID).put("readReplyOrigin", origin);
        return origin;
    }

    private static JSONObject calendarTerminal(String user, String id) throws Exception {
        var data = new JSONObject().put("proposalId", id).put("state", "pending").put("executed", false)
            .put("approvalRequired", false).put("directRequest", true).put("awaitingDeviceExecution", true);
        var action = new JSONObject().put("action", "PROPOSE_DEVICE_ACTION").put("data", data);
        return new JSONObject().put("userMessageId", user).put("messageId", "answer").put("fullText", "Checking")
            .put("actionResults", new JSONArray().put(action));
    }

    // spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
    @Test public void aRoutedCalendarRequestRequiresTheSameTerminalIdsAcceptedByItsClient() throws Exception {
        var session = new ai.alphacompute.alphaphone.AlphaAgentService.Session(7L, "a".repeat(64));
        String key = "00000000-1234-4abc-9000-000000000001";
        var call = new AlphaHeadlessDeviceActionClient.CalendarRequest(
            key, "chat-a", 7L, TEST_AGENT_ID, TEST_IDENTITY_ID, TEST_ENROLLMENT_ID, null, null, Set.of("calendar.edit-draft.v1"));
        assertEquals(call, call.confirmedBy(200, new JSONObject().put("text", "Plain reply")));
        for (String client : List.of("ai.alphacompute.native.assistant", "ai.alphacompute.os.overlay")) {
            var routed = call.addressedTo(session, client, true, () -> true);
            assertNotNull(routed.destination());
            var body = calendarTerminal("user", "edit");
            assertEquals(routed, routed.confirmedBy(200, body));
            assertNull(routed.confirmedBy(202, body));
            body.put("conversationId", "chat-a").put("clientMessageId", key).put("requestId", key);
            assertEquals(routed, routed.confirmedBy(200, body));
            for (String id : List.of("userMessageId", "messageId")) {
                var missing = new JSONObject(body.toString());
                missing.remove(id);
                assertNull(routed.confirmedBy(200, missing));
                for (Object bad : List.of(1, "", "a/b", key)) assertNull(routed.confirmedBy(200, missing.put(id, bad)));
            }
            for (String field : List.of("conversationId", "clientMessageId", "requestId", "failureKind", "abortCause")) {
                assertNull(routed.confirmedBy(200, new JSONObject(body.toString()).put(field, "different")));
            }
            assertNull(routed.confirmedBy(200, new JSONObject(body.toString()).put("ok", false)));
            assertNull(routed.confirmedBy(200, body.put("messageId", "user")));
        }
    }

    // spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
    @Test public void calendarEditBindsTheOfferedCallAndRechecksTheVisitBeforeOpening() throws Exception {
        for (String scenario : List.of("match", "reviewed", "decline", "unbound", "invalid-version", "unknown-field",
            "request", "conversation", "reply", "terminal", "conflict", "owner", "agent", "installation", "enrollment",
            "capability", "key", "epoch", "workflow", "retired", "stale-review", "retired-after-decision",
            "stale-claim", "changed-owner", "changed-enrollment", "wrong-claim", "wrong-digest", "wrong-attempt", "wrong-result",
            "invalid-attempt", "long-attempt",
            "wrong-operation", "paused-for-calendar", "owner-after-open", "owner-after-receipt", "receipt-409", "receipt-lost",
            "receipt-no-body", "receipt-attempt", "receipt-owner", "receipt-state", "receipt-digest", "receipt-id",
            "receipt-outcome", "receipt-mismatched-event", "receipt-enrollment",
            "client-direct", "client-opened", "client-no-match", "client-reviewed", "client-ask", "client-request-review", "client-not-visible",
            "client-no-direct", "client-paused", "client-retire-claim", "client-ask-claim", "client-owner-changed", "client-no-answer",
            "client-sheet-direct", "client-sheet-hidden", "client-sheet-missing", "client-sheet-claim",
            "client-mixed", "client-sheet-duplicate", "client-with-review", "client-with-proposal",
            "wrong-session", "wrong-package")) {
            String id = "edit-" + scenario;
            JSONObject op = new JSONObject().put("type", "calendar_edit_local")
                .put("event", new JSONObject().put("title", "Standup"))
                .put("change", new JSONObject().put("time", "10:00"));
            JSONObject proposal = proposalJson(id, TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z", op);
            JSONObject payload = proposal.getJSONObject("payload");
            String requestKey = "00000000-1234-4abc-9000-000000000001";
            JSONObject origin = attachCalendarOrigin(proposal).put("requestId", requestKey);
            boolean clientTurn = scenario.startsWith("client-");
            boolean reviewed = scenario.equals("reviewed") || scenario.equals("client-reviewed");
            boolean ask = scenario.equals("client-ask");
            boolean reviewPrompt = scenario.equals("client-request-review");
            boolean sheet = scenario.startsWith("client-sheet-");
            boolean visible = !Set.of("client-not-visible", "client-sheet-hidden", "client-sheet-missing").contains(scenario);
            var sheetVisible = new AtomicBoolean(visible);
            boolean directAllowed = !scenario.equals("client-no-direct");
            boolean mixed = Set.of("client-mixed", "client-sheet-duplicate", "client-with-review", "client-with-proposal").contains(scenario);
            boolean automatic = clientTurn && !reviewed && !ask && !reviewPrompt && visible && directAllowed && !mixed;
            var session = new ai.alphacompute.alphaphone.AlphaAgentService.Session(
                scenario.equals("wrong-session") ? 8L : 7L, "a".repeat(64));
            String caller = sheet ? "ai.alphacompute.os.overlay" :
                scenario.equals("wrong-package") ? "ai.alphacompute.native.maps" : "ai.alphacompute.native.assistant";
            if (!reviewed) payload.put("requestMessageId", "owner-message");
            switch (scenario) {
                case "unbound" -> proposal.remove("readReplyOrigin");
                case "invalid-version" -> origin.put("version", "1");
                case "unknown-field" -> origin.put("future", 1);
                case "request" -> origin.put("requestId", "replayed");
                case "conversation" -> origin.put("conversationId", "chat-b");
                case "reply" -> origin.put("inReplyTo", "previous");
                case "owner" -> proposal.put("subjectUserId", "other-owner");
                case "agent" -> proposal.put("agentId", "other-agent").put("requestedBy", "other-agent");
                case "installation" -> payload.put("installationId", "other-install");
                case "enrollment" -> payload.put("enrollmentId", "other-enrollment");
                case "workflow" -> payload.put("workflow", new JSONObject());
            }
            var exec = new FakeDeviceActionExecutor();
            var event = new JSONObject().put("title", "Standup").put("allDay", false)
                .put("start", "2026-12-10T09:00:00.000Z").put("end", "2026-12-10T09:30:00.000Z");
            exec.calendarEditReply = new ActionOpenReceipt(true, new JSONObject().put("version", 1)
                .put("kind", "calendar_edit_local").put("status", "read-only").put("timeZone", "UTC")
                .put("events", new JSONArray().put(event)).toString(), null);
            if (scenario.equals("client-opened")) {
                exec.calendarEditReply = new ActionOpenReceipt(true, new JSONObject().put("version", 1)
                    .put("kind", "calendar_edit_local").put("status", "opened").put("timeZone", "UTC")
                    .put("events", new JSONArray().put(event)).put("shown", event).toString(), null);
            } else if (scenario.equals("client-no-match")) {
                exec.calendarEditReply = new ActionOpenReceipt(true, new JSONObject().put("version", 1)
                    .put("kind", "calendar_edit_local").put("status", "no-match").put("timeZone", "UTC")
                    .put("events", new JSONArray()).toString(), null);
            }
            var askFirst = new AtomicBoolean(ask);
            var finished = new ArrayList<String>();
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor, askFirst::get,
                (destination, source, response) -> finished.add(destination.session().equals(session) + ":" + destination.caller()
                    + ":" + source.requestId() + ":" + source.conversationId() + ":" + source.inReplyTo() + ":" + response.status()));
            List<RecordedRpc> calls = new ArrayList<>();
            var delegate = fullCapabilitiesApproveRpc(calls, proposal);
            var state = client.ensureEnrolled(delegate, 7L);
            var headers = new LinkedHashMap<>(state.headers());
            if (scenario.equals("capability")) headers.put(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES, "calendar.edit-draft.v10");
            if (scenario.equals("key")) headers.put(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_KEY, "other");
            var offered = client.calendarRequest(requestKey, "chat-a", scenario.equals("epoch") ? 8L : 7L, headers);
            if (clientTurn || Set.of("wrong-session", "wrong-package").contains(scenario)) {
                offered = offered.addressedTo(session, caller, directAllowed,
                    sheet && !scenario.equals("client-sheet-missing") ? sheetVisible::get : null);
            }
            var live = new AtomicBoolean(!scenario.equals("retired"));
            var authority = reviewed ? AlphaFilesReply.Authority.REVIEW : scenario.equals("conflict")
                ? AlphaFilesReply.Authority.CONFLICT : AlphaFilesReply.Authority.DIRECT;
            var reply = new AlphaFilesReply(scenario.equals("terminal") ? "another" : "owner-message", Map.of(id, authority));
            if (mixed || scenario.equals("client-direct") || scenario.equals("client-sheet-direct")) {
                var terminal = calendarTerminal("owner-message", id);
                var results = terminal.getJSONArray("actionResults");
                switch (scenario) {
                    case "client-mixed" -> results.put(new JSONObject().put("action", "VIEWS"));
                    case "client-sheet-duplicate" -> results.put(results.getJSONObject(0));
                    case "client-with-review" -> terminal.put("review", new JSONObject());
                    case "client-with-proposal" -> terminal.put("proposal", new JSONObject());
                }
                offered = offered.confirmedBy(200, terminal);
                reply = AlphaFilesReply.from(terminal);
            }
            var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(reply, AlphaFilesReply.Mode.TYPED, live::get,
                () -> sheet ? !visible : visible, null, ignored -> {}, !reviewPrompt, offered, null);
            var claimed = new AtomicBoolean();
            JSONObject context = contextJson();
            if (scenario.equals("changed-owner")) context.put("subjectUserId", "replacement");
            if (scenario.equals("changed-enrollment")) context.put("enrollmentId", "replacement");
            JSONObject decision = new JSONObject(proposal.toString()).put("state", scenario.equals("decline") ? "rejected" : "approved")
                .put("createdAt", "2026-12-09T18:59:00Z").put("resolvedBy", TEST_IDENTITY_ID)
                .put("resolutionReason", "Explicit device review:" + TEST_DIGEST);
            decision.remove("readReplyOrigin");
            decision.remove("digest");
            var decisionReply = new JSONObject().put("digest", TEST_DIGEST).put("proposal", decision);
            JSONObject claim = new JSONObject(decision.toString()).put("state", "executing")
                .put("execution", new JSONObject().put("providerIdempotencyKey", id).put("attemptId", "attempt-1")
                    .put("dispatchStartedAt", "2026-12-09T18:59:01Z"));
            if (scenario.equals("invalid-attempt")) claim.getJSONObject("execution").put("attemptId", "attempt:1");
            if (scenario.equals("long-attempt")) claim.getJSONObject("execution").put("attemptId", "a".repeat(129));
            if (scenario.equals("wrong-claim")) claim.put("id", "old");
            if (scenario.equals("wrong-attempt")) claim.getJSONObject("execution").put("providerIdempotencyKey", "other");
            if (scenario.equals("wrong-result")) claim.put("state", "done");
            if (scenario.equals("wrong-operation")) {
                claim.getJSONObject("payload").getJSONObject("operation").getJSONObject("change").put("time", "11:00");
            }
            var replacement = contextJson().put("subjectUserId", "replacement");
            var posted = new AtomicBoolean();
            var replied = new AtomicBoolean();
            var claimReply = new JSONObject().put("digest", scenario.equals("wrong-digest") ? "d".repeat(64) : TEST_DIGEST)
                .put("proposal", claim);
            AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, requestHeaders) -> {
                var response = delegate.request(method, path, body, requestHeaders);
                if (path.endsWith("/decision")) {
                    if (scenario.equals("retired-after-decision")) live.set(false);
                    return okJson(decisionReply);
                }
                if (path.endsWith("/claim")) {
                    claimed.set(true);
                    if (scenario.equals("stale-claim") || scenario.equals("client-retire-claim")) live.set(false);
                    if (scenario.equals("client-ask-claim")) askFirst.set(true);
                    if (scenario.equals("client-sheet-claim")) sheetVisible.set(false);
                    return okJson(claimReply);
                }
                if (path.endsWith("/read-completion")) {
                    assertTrue(scenario, posted.get() && replied.compareAndSet(false, true));
                    return scenario.equals("client-no-answer") ? CompletableFuture.completedFuture(null) : okJson(new JSONObject());
                }
                if (claimed.get() && path.equals(AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT)) {
                    if (!exec.events.isEmpty() && scenario.equals("client-paused")) live.set(false);
                    if (replied.get() && scenario.equals("client-owner-changed")) return okJson(replacement);
                    if (!exec.events.isEmpty() && scenario.equals("paused-for-calendar")) live.set(false);
                    if (!exec.events.isEmpty() && scenario.equals("owner-after-open")
                        || posted.get() && scenario.equals("owner-after-receipt")) return okJson(replacement);
                    return okJson(context);
                }
                if (path.endsWith("/receipt") && !exec.events.isEmpty()) {
                    assertTrue(scenario, posted.compareAndSet(false, true));
                    if (scenario.equals("receipt-lost")) return CompletableFuture.completedFuture(null);
                    if (scenario.equals("receipt-no-body")) return okJson(new JSONObject());
                    try {
                        var bodyJson = new JSONObject(new String(body, StandardCharsets.UTF_8));
                        var provider = bodyJson.getJSONObject("receipt");
                        var done = new JSONObject(claim.toString()).put("state", "done");
                        var execution = done.getJSONObject("execution").put("providerReceipt", provider);
                        var answer = new JSONObject().put("proposal", done).put("digest", bodyJson.getString("digest"));
                        switch (scenario) {
                            case "receipt-attempt" -> execution.put("attemptId", "previous-attempt");
                            case "receipt-owner" -> done.put("subjectUserId", "another-owner");
                            case "receipt-state" -> done.put("state", "executing");
                            case "receipt-digest" -> answer.put("digest", "c".repeat(64));
                            case "receipt-id" -> provider.put("operationId", "another-id");
                            case "receipt-outcome" -> provider.put("outcome", "failed");
                            case "receipt-mismatched-event" -> provider.getJSONObject("result")
                                .getJSONArray("events").getJSONObject(0).put("title", "Meeting");
                            case "receipt-enrollment" -> done.getJSONObject("payload").put("enrollmentId", "another");
                        }
                        return statusJson(scenario.equals("receipt-409") ? 409 : 200, answer);
                    } catch (Exception malformed) {
                        throw new AssertionError(malformed);
                    }
                }
                return response;
            };
            var prompted = new AtomicBoolean();
            var results = client.pollAndReviewPendingProposals(rpc, 7L, (key, kind, title, detail, approve, cancel, choose) -> {
                assertTrue(scenario, prompted.compareAndSet(false, true));
                if (scenario.equals("stale-review")) live.set(false);
                choose.accept(!scenario.equals("decline"));
            }, turn);
            var expected = switch (scenario) {
                case "match", "reviewed", "paused-for-calendar", "wrong-session", "wrong-package",
                    "client-mixed", "client-sheet-duplicate", "client-with-review", "client-with-proposal",
                    "client-sheet-direct", "client-sheet-hidden", "client-sheet-missing",
                    "client-direct", "client-opened", "client-no-match", "client-reviewed", "client-ask", "client-request-review", "client-not-visible",
                    "client-no-direct", "client-paused", "client-owner-changed", "client-no-answer" -> AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED;
                case "owner-after-open", "owner-after-receipt", "receipt-409", "receipt-lost", "receipt-no-body",
                    "receipt-attempt", "receipt-owner", "receipt-state", "receipt-digest", "receipt-id", "receipt-outcome",
                    "receipt-mismatched-event", "receipt-enrollment" -> AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN;
                case "decline" -> AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER;
                case "stale-review" -> AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNREVIEWED;
                case "invalid-attempt", "long-attempt", "wrong-claim", "wrong-attempt", "wrong-digest", "wrong-result", "wrong-operation" ->
                    AlphaHeadlessDeviceActionClient.ExecutionOutcome.ABORTED;
                case "client-sheet-claim", "client-ask-claim", "client-retire-claim", "stale-claim", "changed-owner", "changed-enrollment", "retired-after-decision" ->
                    AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE;
                default -> null;
            };
            assertEquals(scenario, expected == null ? 0 : 1, results.size());
            if (expected != null) assertEquals(scenario, expected, results.get(0).get(5, TimeUnit.SECONDS));
            testExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertEquals(scenario, expected != null && !automatic, prompted.get());
            assertEquals(scenario, expected != null && !scenario.equals("stale-review"),
                calls.stream().anyMatch(call -> call.path().endsWith("/decision")));
            assertEquals(scenario, expected != null && !Set.of("stale-review", "decline", "retired-after-decision").contains(scenario),
                claimed.get());
            boolean launched = expected == AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED
                || expected == AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN;
            if (launched) {
                assertTrue(scenario, client.pollAndReviewPendingProposals(rpc, 7L, (key, kind, title, detail, approve, cancel, choose) -> {
                    throw new AssertionError("duplicate offer");
                }, turn).isEmpty());
                assertEquals(scenario, !scenario.equals("owner-after-open"), posted.get());
                assertEquals(scenario, scenario.equals("owner-after-open") ? 0L : 1L,
                    calls.stream().filter(call -> call.path().endsWith("/receipt")).count());
            }
            if (scenario.equals("client-no-match")) {
                var call = calls.stream().filter(entry -> entry.path().endsWith("/receipt")).findFirst().orElseThrow();
                var receipt = new JSONObject(call.body()).getJSONObject("receipt");
                assertEquals("applied", receipt.getString("outcome"));
                assertFalse(receipt.has("code"));
                var result = receipt.getJSONObject("result");
                assertEquals("no-match", result.getString("status"));
                assertEquals(0, result.getJSONArray("events").length());
                assertFalse(result.has("shown"));
            }
            if (scenario.equals("paused-for-calendar")) assertFalse(live.get());
            assertEquals(scenario, launched ? List.of("calendar-edit:Standup") : List.of(), exec.events);
            var completions = calls.stream().filter(call -> call.path().contains("read-completion")).toList();
            boolean requested = launched && clientTurn && !scenario.equals("client-opened");
            assertEquals(scenario, requested ? 1 : 0, completions.size());
            if (requested) {
                var completion = completions.get(0);
                assertEquals("POST", completion.method());
                assertEquals(AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS + "/" + id + "/read-completion", completion.path());
                assertEquals(state.headers(), completion.headers());
                var hint = new JSONObject(completion.body());
                assertEquals(7, hint.length());
                assertEquals(1, hint.get("version"));
                assertEquals(id, hint.get("proposalId"));
                assertEquals(TEST_DIGEST, hint.get("digest"));
                assertEquals("attempt-1", hint.get("attemptId"));
                assertEquals("chat-a", hint.get("conversationId"));
                assertEquals(requestKey, hint.get("requestId"));
                assertEquals("owner-message", hint.get("inReplyTo"));
            }
            if (scenario.equals("client-paused")) assertFalse(live.get());
            boolean delivered = requested && !Set.of("client-no-answer", "client-owner-changed").contains(scenario);
            assertEquals(scenario, delivered ? List.of("true:" + caller + ":" + requestKey + ":chat-a:owner-message:200") : List.of(), finished);
        }
    }

    @Test public void creationReportsOnlyTheSignedCalendarDraftAcknowledgment() throws Exception {
        String exact = "{\"view\":\"calendar\",\"route\":\"alpha://calendar/new?title=QA%20Check\"}";
        for (String scenario : List.of("opened", "missing", "held", "refused", "timeout", "stale",
            "wrong-route", "wrong-view", "bad-body", "no-body", "contradictory")) {
            FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
            exec.allowCalendarCreate = !"missing".equals(scenario);
            exec.calendarReply = switch (scenario) {
                case "held" -> new ActionOpenReceipt(false, null, "NotReady");
                case "refused" -> new ActionOpenReceipt(false, null, "RouteRefused");
                case "timeout" -> new ActionOpenReceipt(false, null, "Timeout");
                case "stale" -> new ActionOpenReceipt(false, null, "Stale");
                case "wrong-route" -> new ActionOpenReceipt(true, exact.replace("QA%20Check", "Other"), null);
                case "wrong-view" -> new ActionOpenReceipt(true, exact.replace("\"calendar\"", "\"notes\""), null);
                case "bad-body" -> new ActionOpenReceipt(true, "invalid", null);
                case "no-body" -> new ActionOpenReceipt(true, null, null);
                case "contradictory" -> new ActionOpenReceipt(true, exact, "NotReady");
                default -> new ActionOpenReceipt(true, exact, null);
            };
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor);
            List<RecordedRpc> calls = new ArrayList<>();
            String id = "draft-" + scenario;
            JSONObject proposal = proposalJson(id, TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z",
                new JSONObject().put("type", "calendar_create_local")
                    .put("fields", new JSONObject().put("title", "QA Check")));
            var result = client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(calls, proposal), 7L,
                (title, detail, approve, cancel, choose) -> choose.accept(true)).get(0).get(5, TimeUnit.SECONDS);
            assertEquals(7L, exec.requestedCalendarEpoch);
            assertEquals(scenario, "missing".equals(scenario) ? 0 : 1, exec.events.size());
            assertEquals(1L, calls.stream().filter(call -> call.path().endsWith("/claim")).count());
            assertEquals(1L, calls.stream().filter(call -> call.path().endsWith("/receipt")).count());
            JSONObject receipt = lastReceipt(calls);
            assertFalse(receipt.toString().contains("QA"));
            assertFalse(receipt.toString().contains("calendar/new"));
            if ("opened".equals(scenario)) {
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, result);
                assertEquals("applied", receipt.getString("outcome"));
                assertEquals("opened", receipt.getJSONObject("result").getString("status"));
            } else if (Set.of("missing", "held", "refused").contains(scenario)) {
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE, result);
                assertEquals("failed", receipt.getString("outcome"));
                assertEquals("DEVICE_NOT_DISPATCHED", receipt.getString("code"));
                assertFalse(receipt.has("result"));
            } else {
                assertEquals(scenario, AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN, result);
                assertEquals("unknown", receipt.getString("outcome"));
                assertEquals(id, receipt.getString("operationId"));
                assertFalse(receipt.has("result"));
            }
        }
    }

    @Test public void calendarEditChecksInputAndOnlyTrustsTypedDraftReceipts() throws Exception {
        JSONObject op = new JSONObject().put("type", "calendar_edit_local")
            .put("event", new JSONObject().put("title", "Standup"));
        for (var invalid : List.of(new JSONObject().put("durationMinutes", 1.2), new JSONObject().put("location", 12),
            new JSONObject().put("date", "2026-02-30"), new JSONObject().put("time", "24:00"),
            new JSONObject().put("title", " "), new JSONObject().put("attendees", new JSONArray()))) {
            assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(op.put("change", invalid)));
        }
        op.put("change", new JSONObject().put("description", "New notes").put("location", "").put("durationMinutes", 20));
        var edit = (AlphaHeadlessDeviceActionClient.CalendarEditLocalOperation)
            AlphaHeadlessDeviceActionClient.parseDeviceOperation(op);
        assertEquals("", edit.edit().changeLocation());
        assertEquals("New notes", edit.edit().changeDescription());
        for (String scenario : List.of("decline", "missing", "refused", "timeout", "stale", "details",
            "no-shown", "bad-fields", "wrong-count", "draft-open")) {
            FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
            var summary = new JSONObject().put("title", "Standup").put("start", "2026-12-10T18:00:00.000Z")
                .put("end", "2026-12-10T18:30:00.000Z").put("allDay", false);
            var body = new JSONObject().put("version", 1).put("kind", "calendar_edit_local").put("status", "opened")
                .put("timeZone", "UTC").put("events", new JSONArray().put(summary));
            exec.calendarEditReply = switch (scenario) {
                case "missing" -> null;
                case "refused" -> new ActionOpenReceipt(false, null, "RouteRefused");
                case "timeout" -> new ActionOpenReceipt(false, null, "Timeout");
                case "stale" -> new ActionOpenReceipt(false, null, "Stale");
                case "details" -> new ActionOpenReceipt(true, "{\"view\":\"calendar\",\"route\":\"alpha://calendar/event\"}", null);
                case "bad-fields" -> new ActionOpenReceipt(true, body.put("shown", summary.put("notes", "secret")).toString(), null);
                case "wrong-count" -> new ActionOpenReceipt(true, body.put("status", "several").toString(), null);
                case "draft-open" -> new ActionOpenReceipt(true, body.put("status", scenario).put("events", new JSONArray()).toString(), null);
                default -> new ActionOpenReceipt(true, body.toString(), null);
            };
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor);
            var calls = new ArrayList<RecordedRpc>();
            String id = "edit-" + scenario;
            var proposal = proposalJson(id, TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z", op);
            var result = client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(calls, proposal), 7L,
                (title, detail, approve, cancel, choose) -> {
                    assertTrue(detail.contains("New notes") && detail.contains("20") && detail.contains("Clear location"));
                    choose.accept(!scenario.equals("decline"));
                }).get(0).get(5, TimeUnit.SECONDS);
            if (scenario.equals("decline")) {
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER, result);
                assertTrue(exec.events.isEmpty());
                assertFalse(calls.stream().anyMatch(call -> call.path().endsWith("/claim")));
                continue;
            }
            assertEquals(7L, exec.requestedCalendarEpoch);
            assertEquals(List.of("calendar-edit:Standup"), exec.events);
            var receipt = lastReceipt(calls);
            assertFalse(receipt.toString().contains("secret"));
            if (scenario.equals("draft-open")) {
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, result);
                assertEquals(scenario, receipt.getJSONObject("result").getString("status"));
            } else {
                boolean refused = Set.of("missing", "refused").contains(scenario);
                assertEquals(refused ? "failed" : "unknown", receipt.getString("outcome"));
                assertFalse(receipt.has("result"));
            }
        }
    }

    @Test public void calendarCreateEditDayNextAndAvailabilityMatchQuintReceiptSchemas() throws Exception {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            exec,
            testExecutor
        );

        List<RecordedRpc> createCalls = new ArrayList<>();
        JSONObject createProp = proposalJson(
            "prop-cal-create",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject()
                .put("type", "calendar_create_local")
                .put("fields", new JSONObject()
                    .put("title", "Design Sync")
                    .put("location", "Studio A")
                    .put("start", "2026-12-10T18:00:00.000Z")
                    .put("end", "2026-12-10T19:00:00.000Z")
                    .put("timeZone", "America/Los_Angeles"))
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(createCalls, createProp), 1L, (t, d, a, c, ch) -> ch.accept(true))
                .get(0).get(5, TimeUnit.SECONDS)
        );
        assertEquals("calendar-draft", lastReceipt(createCalls).getJSONObject("result").getString("kind"));
        assertEquals("opened", lastReceipt(createCalls).getJSONObject("result").getString("status"));

        AlphaHeadlessDeviceActionClient.CalendarDayEvent orig = new AlphaHeadlessDeviceActionClient.CalendarDayEvent(
            "Standup", "2026-12-10T17:00:00.000Z", "2026-12-10T17:30:00.000Z", false
        );
        JSONObject found = new JSONObject().put("title", orig.title()).put("allDay", orig.allDay())
            .put("start", orig.startIso()).put("end", orig.endIso());
        JSONObject shown = new JSONObject(found.toString()).put("start", "2026-12-10T18:00:00.000Z")
            .put("end", "2026-12-10T18:30:00.000Z");
        exec.calendarEditReply = new ActionOpenReceipt(true, new JSONObject()
            .put("version", 1).put("kind", "calendar_edit_local").put("status", "opened")
            .put("timeZone", "America/Los_Angeles").put("events", new JSONArray().put(found))
            .put("shown", shown).toString(), null);
        List<RecordedRpc> editCalls = new ArrayList<>();
        JSONObject editProp = proposalJson(
            "prop-cal-edit",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject()
                .put("type", "calendar_edit_local")
                .put("event", new JSONObject().put("title", "Standup").put("date", "2026-12-10"))
                .put("change", new JSONObject().put("time", "10:00"))
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(editCalls, editProp), 1L, (t, d, a, c, ch) -> ch.accept(true))
                .get(0).get(5, TimeUnit.SECONDS)
        );
        JSONObject editRes = lastReceipt(editCalls).getJSONObject("result");
        assertEquals(1, editRes.getInt("version"));
        assertEquals("calendar_edit_local", editRes.getString("kind"));
        assertEquals("opened", editRes.getString("status"));
        assertEquals(1, editRes.getJSONArray("events").length());
        assertEquals("2026-12-10T18:00:00.000Z", editRes.getJSONObject("shown").getString("start"));

        exec.calendarDayResult = new AlphaHeadlessDeviceActionClient.CalendarDayReadResult(
            "read", "America/Los_Angeles", true, List.of(orig)
        );
        List<RecordedRpc> dayCalls = new ArrayList<>();
        JSONObject dayProp = proposalJson(
            "prop-cal-day",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "calendar_read_day").put("date", "2026-12-10").put("days", 2)
        );
        var dayPropRpc = fullCapabilitiesApproveRpc(dayCalls, dayProp);
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED,
            client.pollAndReviewPendingProposals(dayPropRpc, 1L, (key, kind, t, d, a, c, ch) -> ch.accept(true), calendarTurn(client, dayPropRpc, new JSONArray().put(dayProp)))
                .get(0).get(5, TimeUnit.SECONDS)
        );
        JSONObject dayRes = lastReceipt(dayCalls).getJSONObject("result");
        assertEquals("calendar_read_day", dayRes.getString("kind"));
        assertEquals("read", dayRes.getString("status"));
        assertEquals("2026-12-10", dayRes.getString("date"));
        assertEquals(2, dayRes.getInt("days"));
        assertTrue(dayRes.getBoolean("complete"));
        assertEquals(1, dayRes.getJSONArray("events").length());

        Instant winEnd = AlphaHeadlessDeviceActionClient.computeCalendarNextWindowEnd(exec.fixedNow, exec.fixedZone);
        exec.calendarNextResult = new AlphaHeadlessDeviceActionClient.CalendarNextReadResult(
            true,
            AlphaHeadlessDeviceActionClient.formatIsoMillisUtc(exec.fixedNow.toEpochMilli()),
            AlphaHeadlessDeviceActionClient.formatIsoMillisUtc(winEnd.toEpochMilli()),
            exec.fixedZone.getId(),
            new AlphaHeadlessDeviceActionClient.CalendarNextEvent(
                "Flight Check-in",
                "2026-12-09T20:00:00.000Z",
                "2026-12-09T21:00:00.000Z",
                false,
                "upcoming",
                exec.fixedZone.getId()
            )
        );
        List<RecordedRpc> nextCalls = new ArrayList<>();
        JSONObject nextProp = proposalJson(
            "prop-cal-next",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "calendar_read_next")
        );
        var nextPropRpc = fullCapabilitiesApproveRpc(nextCalls, nextProp);
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED,
            client.pollAndReviewPendingProposals(nextPropRpc, 1L, (key, kind, t, d, a, c, ch) -> ch.accept(true), calendarTurn(client, nextPropRpc, new JSONArray().put(nextProp)))
                .get(0).get(5, TimeUnit.SECONDS)
        );
        JSONObject nextRes = lastReceipt(nextCalls).getJSONObject("result");
        assertEquals("calendar_read_next", nextRes.getString("kind"));
        assertEquals("2027-01-08T08:00:00.000Z", nextRes.getJSONObject("window").getString("end"));
        assertEquals("upcoming", nextRes.getJSONObject("event").getString("timing"));

        exec.calendarNextResult = AlphaHeadlessDeviceActionClient.CalendarNextReadResult.unavailable();
        List<RecordedRpc> nextDeniedCalls = new ArrayList<>();
        JSONObject nextDeniedProp = proposalJson(
            "prop-cal-next-denied",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "calendar_read_next")
        );
        var nextDeniedPropRpc = fullCapabilitiesApproveRpc(nextDeniedCalls, nextDeniedProp);
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE,
            client.pollAndReviewPendingProposals(nextDeniedPropRpc, 1L, (key, kind, t, d, a, c, ch) -> ch.accept(true), calendarTurn(client, nextDeniedPropRpc, new JSONArray().put(nextDeniedProp)))
                .get(0).get(5, TimeUnit.SECONDS)
        );
        JSONObject nextDeniedReceipt = lastReceipt(nextDeniedCalls);
        assertEquals("failed", nextDeniedReceipt.getString("outcome"));
        assertEquals(AlphaHeadlessDeviceActionClient.NOT_DISPATCHED_CODE, nextDeniedReceipt.getString("code"));
        assertFalse(nextDeniedReceipt.has("result"));

        var answer = new JSONObject().put("version", 1).put("kind", "calendar_availability").put("calendarCount", 2)
            .put("window", new JSONObject().put("start", "2026-12-10T16:00:00.000Z").put("end", "2026-12-10T22:00:00.000Z")
                .put("timeZone", "America/Los_Angeles")).put("status", "busy").put("transparentIgnored", 1)
            .put("busy", new JSONArray()
                .put(new JSONObject().put("start", "2026-12-10T16:00:00.000Z").put("end", "2026-12-10T17:30:00.000Z")
                    .put("allDay", false).put("tentative", true))
                .put(new JSONObject().put("start", "2026-12-10T21:00:00.000Z").put("end", "2026-12-10T22:00:00.000Z")
                    .put("allDay", false).put("tentative", false)));
        exec.reviewedAvailability = new ActionOpenReceipt(true, answer.toString(), null);
        List<RecordedRpc> availCalls = new ArrayList<>();
        JSONObject availProp = proposalJson(
            "prop-cal-avail",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject()
                .put("type", "calendar_availability")
                .put("start", "2026-12-10T16:00:00.000Z")
                .put("end", "2026-12-10T22:00:00.000Z")
                .put("timeZone", "America/Los_Angeles")
        );
        var availPropRpc = fullCapabilitiesApproveRpc(availCalls, availProp);
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED,
            client.pollAndReviewPendingProposals(availPropRpc, 1L, (key, kind, t, d, a, c, ch) -> ch.accept(true), calendarTurn(client, availPropRpc, new JSONArray().put(availProp)))
                .get(0).get(5, TimeUnit.SECONDS)
        );
        JSONObject availRes = lastReceipt(availCalls).getJSONObject("result");
        assertEquals("calendar_availability", availRes.getString("kind"));
        assertEquals("busy", availRes.getString("status"));
        assertEquals(2, availRes.getInt("calendarCount"));
        assertEquals(1, availRes.getInt("transparentIgnored"));
        JSONArray busy = availRes.getJSONArray("busy");
        assertEquals(2, busy.length());
        assertEquals("2026-12-10T16:00:00.000Z", busy.getJSONObject(0).getString("start"));
        assertEquals("2026-12-10T17:30:00.000Z", busy.getJSONObject(0).getString("end"));
        assertTrue(busy.getJSONObject(0).getBoolean("tentative"));
        assertEquals("2026-12-10T21:00:00.000Z", busy.getJSONObject(1).getString("start"));
        assertEquals("2026-12-10T22:00:00.000Z", busy.getJSONObject(1).getString("end"));
        assertTrue(exec.events.contains("calendar-availability:2026-12-10T16:00:00.000Z:2026-12-10T22:00:00.000Z:America/Los_Angeles:1"));
        for (String scenario : List.of("cancel", "timeout", "unknown", "extra", "names", "changed", "stale", "truncated",
            "not-ordered", "wrong-count", "wrong-type", "contradiction", "no-duration", "other-zone")) {
            JSONObject altered = new JSONObject(answer.toString());
            var first = altered.getJSONArray("busy").getJSONObject(0);
            switch (scenario) {
                case "unknown" -> altered.put("status", "unknown");
                case "extra" -> altered.put("titles", "private");
                case "names" -> first.put("title", "private");
                case "changed" -> altered.getJSONObject("window").put("start", "2026-12-10T17:00:00.000Z");
                case "stale" -> first.put("start", "2026-12-10T15:59:59.000Z");
                case "truncated" -> altered.put("transparentIgnored", 201);
                case "not-ordered" -> altered.getJSONArray("busy").put(first);
                case "wrong-count" -> altered.put("calendarCount", 17);
                case "wrong-type" -> first.put("allDay", "true");
                case "contradiction" -> altered.put("status", "free");
                case "no-duration" -> first.put("start", first.get("end"));
                case "other-zone" -> altered.getJSONObject("window").put("timeZone", "UTC");
            }
            exec.reviewedAvailability = switch (scenario) {
                case "timeout" -> null;
                case "cancel" -> new ActionOpenReceipt(false, altered.toString(), "RouteRefused");
                default -> new ActionOpenReceipt(true, altered.toString(), null);
            };
            var rejected = new ArrayList<RecordedRpc>();
            var changed = new JSONObject(availProp.toString()).put("id", "availability-" + scenario);
            var changedRpc = fullCapabilitiesApproveRpc(rejected, changed);
            var results = client.pollAndReviewPendingProposals(changedRpc, 1L,
                (key, kind, title, detail, approve, cancel, choose) -> {
                    assertEquals("Choose calendars", approve);
                    choose.accept(true);
                }, calendarTurn(client, changedRpc, new JSONArray().put(changed)));
            assertEquals(scenario, AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE, results.get(0).get(5, TimeUnit.SECONDS));
            assertFalse(scenario, lastReceipt(rejected).has("result"));
        }
    }

    @Test public void parseDeviceOperationRejectsDisallowedSilentOpsAndInvalidPayloads() throws Exception {
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(new JSONObject().put("type", "sms_send")));
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(new JSONObject().put("type", "mms_send")));
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(new JSONObject().put("type", "phone_call")));
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "camera_capture_photo").put("lens", "macro")
        ));
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "browser_navigate").put("url", "javascript:alert(1)")
        ));
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "browser_navigate").put("url", "https://user:pass@example.com/")
        ));
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "browser_navigate").put("url", "file:///etc/passwd")
        ));
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "calendar_read_day").put("date", "2026-13-40").put("days", 1)
        ));
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "calendar_availability")
                .put("start", "2026-12-10T20:00:00.000Z")
                .put("end", "2026-12-10T19:00:00.000Z")
                .put("timeZone", "UTC")
        ));
        for (String badStart : List.of("2026-12-10T16:00:00.00001Z", "2026-12-10T16:00:00Z",
                "2026-12-10T16:00:00.000+00:00", "+12026-12-10T16:00:00.000Z", "2026-12-09T24:00:00.000Z")) {
            assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
                new JSONObject().put("type", "calendar_availability").put("start", badStart)
                    .put("end", "2026-12-10T19:00:00.000Z").put("timeZone", "UTC")
            ));
        }
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "open_view").put("view", "not_a_real_view")
        ));
        for (String narrowing : List.of("{\"from\":1}", "{\"to\":2}", "{\"favorite\":true}", "{\"album\":\"screenshots\"}", "{\"kind\":\"image\"}")) {
            assertNull(narrowing, AlphaHeadlessDeviceActionClient.parseDeviceOperation(
                new JSONObject(narrowing).put("type", "photos_filter").put("text", "beach")));
        }
    }

    @Test public void uriBuildersAndSanitizersMatchNativeHandlersAndQuintFormats() {
        assertEquals("alpha://phone/keypad", AlphaHeadlessDeviceActionClient.buildPhoneKeypadUri(null));
        assertEquals(
            "alpha://phone/keypad?number=%2B15550101234",
            AlphaHeadlessDeviceActionClient.buildPhoneKeypadUri("+15550101234")
        );
        assertEquals(
            "alpha://phone/dial?number=%2B15550101234",
            AlphaHeadlessDeviceActionClient.buildPhoneDialUri("+15550101234")
        );
        assertEquals(
            "alpha://contacts/view?q=Alex%20Rivera",
            AlphaHeadlessDeviceActionClient.buildContactShowUri("Alex Rivera")
        );
        assertEquals(
            "alpha://contacts/new?name=Alex%20Rivera&phone=%2B15550101234&phone2=%2B15550105678&email=alex%40example.com",
            AlphaHeadlessDeviceActionClient.buildContactCreateUri("Alex Rivera", List.of("+15550101234", "+15550105678"), List.of("alex@example.com"))
        );
        assertEquals(
            "alpha://calendar/new?title=Sync&startMs=1000&endMs=2000&location=HQ&description=Notes",
            AlphaHeadlessDeviceActionClient.buildCalendarCreateUri("Sync", 1000L, 2000L, "HQ", "Notes")
        );
        assertEquals("alpha://calendar/edit", ai.alphacompute.ipc.AlphaCalendarEdit.URI);
        assertEquals(
            "alpha://browser/open?url=https%3A%2F%2Fexample.com%2Fdocs",
            AlphaHeadlessDeviceActionClient.buildBrowserOpenUri("https://example.com/docs")
        );
        assertNull(AlphaHeadlessDeviceActionClient.buildBrowserOpenUri("javascript:alert(1)"));
        assertEquals(
            "alpha://browser/search?q=alpha%20phone",
            AlphaHeadlessDeviceActionClient.buildBrowserSearchUri("alpha phone", null)
        );
        assertEquals(
            "alpha://browser/search?q=release%20notes&site=https%3A%2F%2Fexample.com%2F",
            AlphaHeadlessDeviceActionClient.buildBrowserSearchUri("release notes", "https://example.com/")
        );
        assertNull(AlphaHeadlessDeviceActionClient.buildBrowserSearchUri("words", "example.com"));
        assertNull(AlphaHeadlessDeviceActionClient.buildBrowserSearchUri("words", "http://example.com/"));
        assertNull(AlphaHeadlessDeviceActionClient.buildBrowserSearchUri("words", "https://owner@example.com/"));
        assertEquals("2026-12-09T18:00:00.000Z", AlphaHeadlessDeviceActionClient.formatIsoMillisUtc(
            Instant.parse("2026-12-09T18:00:00Z").toEpochMilli()
        ));
        assertEquals("+15550101234", AlphaHeadlessDeviceActionClient.normalizePhoneNumber("+1 (555) 010-1234"));
        assertNull(AlphaHeadlessDeviceActionClient.normalizePhoneNumber("no-digits"));
        assertEquals("1234", AlphaHeadlessDeviceActionClient.extractLastFourDigits("(555) 010-1234"));
        assertEquals("Hello World", AlphaHeadlessDeviceActionClient.sanitizeSafeText("Hello\u0007\u202E World", 128));
        AtomicBoolean threw = new AtomicBoolean(false);
        try {
            String clean = AlphaHeadlessDeviceActionClient.sanitizeSafeBody("Line 1\nLine 2\u0000\u2066!", 500);
            assertEquals("Line 1\nLine 2!", clean);
        } catch (RuntimeException unexpected) {
            threw.set(true);
        }
        assertFalse(threw.get());
    }

    @Test public void browserDispatchNeedsAnAcknowledgmentForTheSamePageOrSearch() throws Exception {
        for (String scenario : List.of("wrong-url", "wrong-query", "wrong-site", "refused", "timeout", "stale", "missing", "wrong-view")) {
            FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
            exec.browserReply = switch (scenario) {
                case "refused" -> new ActionOpenReceipt(false, null, "RouteRefused");
                case "timeout" -> new ActionOpenReceipt(false, null, "Timeout");
                case "stale" -> new ActionOpenReceipt(false, null, "Stale");
                case "missing" -> new ActionOpenReceipt(true, null, null);
                case "wrong-view" -> new ActionOpenReceipt(true, "{\"view\":\"files\",\"url\":\"https://example.com/\"}", null);
                case "wrong-query" -> new ActionOpenReceipt(true, "{\"view\":\"browser\",\"query\":\"other\",\"site\":\"https://example.com/\"}", null);
                case "wrong-site" -> new ActionOpenReceipt(true, "{\"view\":\"browser\",\"query\":\"fixture\",\"site\":\"https://example.org/\"}", null);
                default -> new ActionOpenReceipt(true, "{\"view\":\"browser\",\"url\":\"https://example.org/\"}", null);
            };
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor);
            var operation = scenario.equals("wrong-site") || scenario.equals("wrong-query")
                ? new JSONObject().put("type", "browser_search").put("query", "fixture").put("site", "https://example.com/")
                : new JSONObject().put("type", "browser_navigate").put("url", "https://example.com/").put("newTab", true);
            var proposal = proposalJson("browser-" + scenario, TEST_DIGEST, TEST_ENROLLMENT_ID, "pending",
                "2026-12-09T19:00:00Z", operation);
            List<RecordedRpc> calls = new ArrayList<>();
            var result = client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(calls, proposal), 1L,
                (title, detail, approve, cancel, decide) -> decide.accept(true)).get(0).get(5, TimeUnit.SECONDS);
            assertEquals(scenario, scenario.equals("refused") ? AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE
                : AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN, result);
            var receipt = lastReceipt(calls);
            assertEquals(scenario, scenario.equals("refused") ? "failed" : "unknown", receipt.getString("outcome"));
            assertFalse(receipt.has("result"));
            assertFalse(receipt.toString().contains("example."));
            assertEquals(1, exec.events.size());
        }
    }

    @Test public void approvedBrowserNavigationChecksTheExactEncodedDestination() throws Exception {
        String requested = "https://example.org/café?q=a%2Fb#menu";
        String expected = "https://example.org/caf%C3%A9?q=a%2Fb#menu";
        for (String reported : List.of(expected, expected.replace("%2F", "/"), expected + "-other")) {
            var exec = new FakeDeviceActionExecutor();
            exec.browserReply = new ActionOpenReceipt(true,
                new JSONObject().put("view", "browser").put("url", reported).toString(), null);
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor);
            var operation = new JSONObject().put("type", "browser_navigate").put("url", requested).put("newTab", true);
            var proposal = proposalJson("browser-encoded", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending",
                "2026-12-09T19:00:00Z", operation);
            List<RecordedRpc> calls = new ArrayList<>();
            var result = client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(calls, proposal), 1L,
                (title, detail, approve, cancel, decide) -> {
                    assertEquals(requested, detail);
                    decide.accept(true);
                }).get(0).get(5, TimeUnit.SECONDS);
            boolean exact = expected.equals(reported);
            assertEquals(exact ? AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED
                : AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN, result);
            assertEquals(List.of("browser-open:" + requested + ":true"), exec.events);
            var receipt = lastReceipt(calls);
            assertEquals(exact ? "applied" : "unknown", receipt.getString("outcome"));
            assertFalse(receipt.has("result"));
            assertFalse(receipt.toString().contains("example.org"));
        }
    }

    @Test public void browserNavigateAndBrowserSearchRequireOwnerReviewAndOmitReceiptResult() throws Exception {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            exec,
            testExecutor
        );

        List<RecordedRpc> navCalls = new ArrayList<>();
        JSONObject navProp = proposalJson(
            "prop-browser-nav",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject()
                .put("type", "browser_navigate")
                .put("url", "https://example.com")
        );
        AtomicReference<Consumer<Boolean>> navChoice = new AtomicReference<>();
        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> navFutures =
            client.pollAndReviewPendingProposals(
                fullCapabilitiesApproveRpc(navCalls, navProp),
                1L,
                (title, detail, approve, cancel, choose) -> {
                    assertEquals("Open website in Browser?", title);
                    assertEquals("https://example.com", detail);
                    assertEquals("Open link", approve);
                    assertEquals("Cancel", cancel);
                    navChoice.set(choose);
                }
            );
        assertTrue(exec.events.isEmpty());
        navChoice.get().accept(true);
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, navFutures.get(0).get(5, TimeUnit.SECONDS));
        assertEquals(List.of("browser-open:https://example.com:false"), exec.events);
        JSONObject navReceipt = lastReceipt(navCalls);
        assertEquals("applied", navReceipt.getString("outcome"));
        assertEquals("prop-browser-nav", navReceipt.getString("operationId"));
        assertFalse(navReceipt.has("result"));

        List<RecordedRpc> cancelCalls = new ArrayList<>();
        JSONObject cancelProp = proposalJson(
            "prop-browser-cancel",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject()
                .put("type", "browser_navigate")
                .put("url", "https://example.org/new")
                .put("newTab", true)
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER,
            client.pollAndReviewPendingProposals(
                fullCapabilitiesApproveRpc(cancelCalls, cancelProp),
                1L,
                (title, detail, approve, cancel, choose) -> {
                    assertEquals("Open website in new tab?", title);
                    choose.accept(false);
                }
            ).get(0).get(5, TimeUnit.SECONDS)
        );
        assertFalse(exec.events.contains("browser-open:https://example.org/new:true"));

        List<RecordedRpc> searchCalls = new ArrayList<>();
        JSONObject searchProp = proposalJson(
            "prop-browser-search",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject()
                .put("type", "browser_search")
                .put("query", "pixel 10a")
                .put("site", "https://example.com/")
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED,
            client.pollAndReviewPendingProposals(
                fullCapabilitiesApproveRpc(searchCalls, searchProp),
                1L,
                (title, detail, approve, cancel, choose) -> {
                    assertEquals("Search in Browser?", title);
                    assertEquals("Search https://example.com/ for: pixel 10a", detail);
                    assertEquals("Search", approve);
                    choose.accept(true);
                }
            ).get(0).get(5, TimeUnit.SECONDS)
        );
        assertTrue(exec.events.contains("browser-search:pixel 10a:https://example.com/"));
        for (Object invalid : List.of("example.com", "", "http://example.com/", "https://owner@example.com/", JSONObject.NULL)) {
            assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
                new JSONObject().put("type", "browser_search").put("query", "words").put("site", invalid)
            ));
        }
        JSONObject searchReceipt = lastReceipt(searchCalls);
        assertEquals("applied", searchReceipt.getString("outcome"));
        assertEquals("prop-browser-search", searchReceipt.getString("operationId"));
        assertFalse(searchReceipt.has("result"));
    }

    // spec/app/browser/index.md, "Story: Let the agent open a page"
    @Test public void browserTabProposalRequiresItsExactFormAndNeverNarrowsCloseAll() throws Exception {
        var exec = new FakeDeviceActionExecutor();
        var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, ignored -> null, exec, testExecutor, () -> false);
        for (String type : List.of("browser_tab_new", "browser_tab_switch", "browser_tab_close")) {
            var command = new JSONObject().put("type", type);
            if (type.endsWith("_switch")) command.put("target", "example.org");
            var parsed = AlphaHeadlessDeviceActionClient.parseDeviceOperation(command);
            assertNotNull(type, parsed);
            assertEquals(type, parsed.type());
            assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(command.put("all", true)));
            assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(command.put("all", false)));
            command.remove("all");
            assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(command.put("type", " " + type)));
        }
        for (Object target : List.of(1, true, JSONObject.NULL, " ", "x".repeat(129), "news\npage")) {
            for (String type : List.of("browser_tab_switch", "browser_tab_close")) {
                assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
                    new JSONObject().put("type", type).put("target", target)));
            }
        }
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(new JSONObject().put("type", "browser_tab_switch")));
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "browser_tab_new").put("private", "true")));
        assertEquals(List.of("browser.tabs.v1"), client.computeNegotiatedCapabilities(Set.of("browser.tabs.v1", "browser.tabs.close-all.v1")));
        exec.installedApps.remove("browser");
        assertTrue(client.computeNegotiatedCapabilities(Set.of("browser.tabs.v1")).isEmpty());
    }

    // spec/app/browser/index.md, "Story: Let the agent open a page"
    @Test public void browserTabsStayInTheBoundVisitAndCloseAlwaysWaitsForReview() throws Exception {
        for (String scenario : List.of("switch", "new", "private", "close", "decline", "stale-review", "ask", "spoken",
            "missing-words", "changed-after-claim", "ask-after-claim", "other-owner", "different-message", "workflow",
            "orphan", "wrong-installation", "multi", "unknown", "unavailable", "epoch")) {
            var exec = new FakeDeviceActionExecutor();
            var ask = new AtomicBoolean(scenario.equals("ask"));
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, ignored -> null, exec, testExecutor, ask::get);
            boolean closing = Set.of("close", "decline", "stale-review").contains(scenario);
            String id = "tab-" + scenario;
            var op = new JSONObject();
            if (closing) op.put("type", "browser_tab_close");
            else if (scenario.equals("private")) op.put("type", "browser_tab_new").put("private", true);
            else if (scenario.equals("new")) op.put("type", "browser_tab_new");
            else op.put("type", "browser_tab_switch").put("target", "example");
            var row = proposalJson(id, TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z", op);
            var payload = row.getJSONObject("payload").put("requestMessageId", "message");
            switch (scenario) {
                case "other-owner" -> payload.put("enrollmentId", "another");
                case "different-message" -> payload.put("requestMessageId", "another");
                case "wrong-installation" -> payload.put("installationId", "another");
                case "workflow" -> payload.put("workflow", JSONObject.NULL);
                case "ask" -> payload.remove("requestMessageId");
            }
            var trace = new ArrayList<RecordedRpc>();
            var current = new AtomicBoolean(true);
            String[] offered = scenario.equals("unavailable") ? new String[] { "browser.search.v1" }
                : new String[] { "browser.tabs.v1", "browser.open-direct.v1", "browser.search.v1" };
            var server = approveRpcWithCaps(trace, row, offered);
            AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
                var result = server.request(method, path, body, headers);
                if (path.endsWith("/claim")) {
                    if (scenario.equals("changed-after-claim")) current.set(false);
                    if (scenario.equals("ask-after-claim")) ask.set(true);
                }
                return result;
            };
            var actions = new LinkedHashMap<String, AlphaFilesReply.Authority>();
            actions.put(id, ask.get() || closing && !scenario.equals("close")
                ? AlphaFilesReply.Authority.REVIEW : AlphaFilesReply.Authority.DIRECT);
            if (scenario.equals("multi")) actions.put("additional", AlphaFilesReply.Authority.DIRECT);
            var reply = new AlphaFilesReply("message", actions);
            var mode = scenario.equals("spoken") ? AlphaFilesReply.Mode.SPOKEN :
                ask.get() ? AlphaFilesReply.Mode.REVIEW : AlphaFilesReply.Mode.TYPED;
            String words = switch (scenario) {
                case "new" -> "Open a new tab";
                case "private" -> "Open a new private tab";
                case "missing-words" -> "Switch to another site";
                default -> "Switch to the Example tab";
            };
            var tabs = new AlphaHeadlessDeviceActionClient.BrowserTurn(scenario.equals("epoch") ? 2 : 1, mode, words, operation ->
                new AlphaHeadlessDeviceActionClient.BoundAction() {
                    public boolean current() { return current.get(); }
                    public AlphaHeadlessDeviceActionClient.ExecutionOutcome execute() {
                        exec.events.add(operation.type());
                        return scenario.equals("unknown") ? AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN
                            : AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED;
                    }
                });
            var frame = scenario.equals("orphan") ? null : tabs;
            var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(reply, AlphaFilesReply.Mode.NONE, () -> true,
                () -> false, null, ignored -> {}, false, null, null, null, frame);
            var plain = client.ensureEnrolled(rpc, 1L).headers();
            String key = AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES;
            assertFalse(plain.get(key).toString().contains("browser.tabs.v1"));
            var scoped = client.browserTurnHeaders(plain, turn.mode(), frame);
            assertEquals(scenario, frame != null && !scenario.equals("unavailable") && !scenario.equals("epoch"),
                scoped.get(key).toString().contains("browser.tabs.v1"));
            var reviewed = new AtomicBoolean();
            var results = client.pollAndReviewPendingProposals(rpc, 1L,
                (review, kind, title, detail, yes, no, choose) -> {
                    assertTrue(exec.events.isEmpty());
                    assertFalse(trace.stream().anyMatch(call -> call.path().endsWith("/claim")));
                    reviewed.set(true);
                    if (scenario.equals("stale-review")) current.set(false);
                    choose.accept(!scenario.equals("decline"));
                    choose.accept(true);
                }, turn);
            if (Set.of("other-owner", "different-message", "wrong-installation", "workflow", "orphan", "multi", "unavailable", "epoch").contains(scenario)) {
                assertTrue(scenario, results.isEmpty() && !reviewed.get() && exec.events.isEmpty());
                continue;
            }
            var outcome = results.get(0).get(5, TimeUnit.SECONDS);
            assertEquals(scenario, closing || Set.of("ask", "spoken", "missing-words").contains(scenario), reviewed.get());
            if (scenario.equals("decline") || scenario.equals("stale-review")) {
                assertTrue(exec.events.isEmpty());
                assertFalse(trace.stream().anyMatch(c -> c.path().endsWith("/claim")));
                assertEquals(scenario, scenario.equals("decline") ? AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER
                    : AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNREVIEWED, outcome);
                continue;
            }
            assertEquals(1L, trace.stream().filter(c -> c.path().endsWith("/claim")).count());
            assertEquals(1L, trace.stream().filter(c -> c.path().endsWith("/receipt")).count());
            var receipt = lastReceipt(trace);
            assertFalse(receipt.has("result"));
            if (scenario.endsWith("-after-claim")) {
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE, outcome);
                assertTrue(exec.events.isEmpty());
                assertEquals("failed", receipt.getString("outcome"));
            } else {
                assertEquals(scenario, List.of(op.getString("type")), exec.events);
                assertEquals(scenario, scenario.equals("unknown") ? "unknown" : "applied", receipt.getString("outcome"));
                assertTrue(client.pollAndReviewPendingProposals(rpc, 1L,
                    (review, kind, title, detail, yes, no, choose) -> { throw new AssertionError(); }, turn).isEmpty());
            }
        }
    }

    // spec/app/browser/index.md, "Story: Let the agent open a page"
    @Test public void browserTabProposalLifecycleIncludesBrowserTabsCapabilityOnlyForBoundTurns() throws Exception {
        for (String scenario : List.of("switch-direct", "close-approve", "close-reject", "unbound-turn", "wrong-epoch")) {
            var exec = new FakeDeviceActionExecutor();
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, ignored -> null, exec, testExecutor, () -> false);
            boolean switching = scenario.equals("switch-direct");
            String id = "tab-cap-" + scenario;
            var op = switching
                ? new JSONObject().put("type", "browser_tab_switch").put("target", "wikipedia")
                : new JSONObject().put("type", "browser_tab_close");
            var row = proposalJson(id, TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z", op);
            var payload = row.getJSONObject("payload");
            if (switching) payload.put("requestMessageId", "message");

            var trace = new ArrayList<RecordedRpc>();
            var base = approveRpcWithCaps(trace, row, new String[] {
                "browser.tabs.v1", "browser.open-direct.v1", "browser.search.v1"
            });
            // Mirror Eliza proposal-review.vibe: GET /proposals filters out and POST /decision|/claim|/receipt
            // rejects (409 proposal_scope_refused) browser_tab_* when x-eliza-device-capabilities lacks browser.tabs.v1.
            AlphaHeadlessDeviceActionClient.Rpc gatedRpc = (method, path, body, headers) -> {
                Object rawCaps = headers == null ? null : headers.get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES);
                boolean hasBrowserTabs = rawCaps instanceof String caps
                    && java.util.Arrays.asList(caps.split(",")).contains(AlphaHeadlessDeviceActionClient.CAP_BROWSER_TABS_V1);
                if (AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path) && !hasBrowserTabs) {
                    trace.add(new RecordedRpc(method, path, body == null ? "" : new String(body, StandardCharsets.UTF_8),
                        new LinkedHashMap<>(headers)));
                    try {
                        return okJson(new JSONObject().put("proposals", new JSONArray()));
                    } catch (Exception failed) {
                        throw new RuntimeException(failed);
                    }
                }
                if ((path.endsWith("/decision") || path.endsWith("/claim") || path.endsWith("/receipt")) && !hasBrowserTabs) {
                    trace.add(new RecordedRpc(method, path, body == null ? "" : new String(body, StandardCharsets.UTF_8),
                        new LinkedHashMap<>(headers)));
                    try {
                        return statusJson(409, new JSONObject().put("error", "proposal_scope_refused"));
                    } catch (Exception failed) {
                        throw new RuntimeException(failed);
                    }
                }
                return base.request(method, path, body, headers);
            };

            var actions = new LinkedHashMap<String, AlphaFilesReply.Authority>();
            actions.put(id, switching ? AlphaFilesReply.Authority.DIRECT : AlphaFilesReply.Authority.REVIEW);
            var reply = new AlphaFilesReply("message", actions);
            String words = switching ? "Can you switch back to the wikipedia tab" : "Close the current browser tab";
            var boundTurn = new AlphaHeadlessDeviceActionClient.BrowserTurn(
                scenario.equals("wrong-epoch") ? 2L : 1L,
                AlphaFilesReply.Mode.TYPED,
                words,
                operation -> new AlphaHeadlessDeviceActionClient.BoundAction() {
                    public boolean current() { return true; }
                    public AlphaHeadlessDeviceActionClient.ExecutionOutcome execute() {
                        exec.events.add(operation.type() + (operation.target() == null ? "" : ":" + operation.target()));
                        return AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED;
                    }
                }
            );
            var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(
                reply, AlphaFilesReply.Mode.NONE, () -> true, () -> false, null, ignored -> {},
                false, null, null, null, scenario.equals("unbound-turn") ? null : boundTurn
            );

            var enrollment = client.ensureEnrolled(gatedRpc, 1L);
            assertNotNull(enrollment);
            String ordinaryCaps = String.valueOf(enrollment.headers().get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES));
            assertFalse("Enrollment headers must never leak browser.tabs.v1",
                java.util.Arrays.asList(ordinaryCaps.split(",")).contains(AlphaHeadlessDeviceActionClient.CAP_BROWSER_TABS_V1));

            var reviewTitle = new AtomicReference<String>();
            var reviewDetail = new AtomicReference<String>();
            var results = client.pollAndReviewPendingProposals(gatedRpc, 1L,
                (review, kind, title, detail, yes, no, choose) -> {
                    reviewTitle.set(title);
                    reviewDetail.set(detail);
                    choose.accept(!scenario.equals("close-reject"));
                }, turn);

            if (scenario.equals("unbound-turn") || scenario.equals("wrong-epoch")) {
                assertTrue(scenario, results.isEmpty());
                assertNull(scenario, reviewTitle.get());
                RecordedRpc poll = trace.stream()
                    .filter(c -> AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(c.path()))
                    .findFirst().orElseThrow();
                String pollCaps = String.valueOf(poll.headers().get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES));
                assertFalse(scenario + " poll must not send browser.tabs.v1",
                    java.util.Arrays.asList(pollCaps.split(",")).contains(AlphaHeadlessDeviceActionClient.CAP_BROWSER_TABS_V1));
                continue;
            }

            assertEquals(scenario, 1, results.size());
            var outcome = results.get(0).get(5, TimeUnit.SECONDS);
            if (switching) {
                assertNull(reviewTitle.get());
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, outcome);
                assertEquals(List.of("browser_tab_switch:wikipedia"), exec.events);
            } else if (scenario.equals("close-approve")) {
                assertEquals("Close tab?", reviewTitle.get());
                assertEquals("Current tab in Browser", reviewDetail.get());
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, outcome);
                assertEquals(List.of("browser_tab_close"), exec.events);
            } else {
                assertEquals("Close tab?", reviewTitle.get());
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER, outcome);
                assertTrue(exec.events.isEmpty());
            }
            for (RecordedRpc call : trace) {
                if (AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(call.path())
                    || call.path().endsWith("/decision")
                    || call.path().endsWith("/claim")
                    || call.path().endsWith("/receipt")) {
                    String sentCaps = String.valueOf(call.headers().get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES));
                    assertTrue(scenario + " " + call.path() + " must send browser.tabs.v1",
                        java.util.Arrays.asList(sentCaps.split(",")).contains(AlphaHeadlessDeviceActionClient.CAP_BROWSER_TABS_V1));
                }
            }
        }
    }

    @Test public void browserDirectAuthorityRequiresAnExactDeviceEnvelopeAndOperation() throws Exception {
        for (String scenario : List.of("search", "navigate", "action", "missing", "version", "workflow", "id", "enrollment",
            "extra", "extra-nav", "normalized")) {
            var exec = new FakeDeviceActionExecutor();
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor, () -> false);
            String id = "prop-browser-" + scenario;
            JSONObject operation = scenario.equals("navigate") || scenario.equals("extra-nav")
                ? new JSONObject().put("type", "browser_navigate").put("url", "https://example.com").put("newTab", true)
                : new JSONObject().put("type", "browser_search").put("query", "fixture").put("site", "https://example.com/");
            JSONObject proposal = proposalJson(id, TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z", operation);
            JSONObject payload = proposal.getJSONObject("payload").put("requestMessageId", "browser-turn");
            switch (scenario) {
                case "action" -> payload.put("action", "other");
                case "missing" -> payload.remove("version");
                case "version" -> payload.put("version", "1");
                case "workflow" -> payload.put("workflow", JSONObject.NULL);
                case "id" -> proposal.put("id", " " + id);
                case "enrollment" -> payload.put("enrollmentId", TEST_ENROLLMENT_ID + " ");
                case "extra", "extra-nav" -> operation.put("unrecognized", true);
                case "normalized" -> operation.put("type", " browser_search");
            }
            var reply = new AlphaFilesReply("browser-turn", Map.of(id, AlphaFilesReply.Authority.DIRECT));
            var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(reply, AlphaFilesReply.Mode.TYPED,
                () -> true, () -> true, null, ignored -> {});
            AtomicBoolean reviewed = new AtomicBoolean();
            var outcome = client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(new ArrayList<>(), proposal), 1L,
                (key, kind, title, detail, yes, no, choose) -> {
                    reviewed.set(true);
                    choose.accept(false);
                }, turn).get(0).get(5, TimeUnit.SECONDS);
            boolean direct = scenario.equals("search") || scenario.equals("navigate");
            assertEquals(scenario, !direct, reviewed.get());
            assertEquals(scenario, direct ? AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED
                : AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER, outcome);
            assertEquals(scenario, !direct, exec.events.isEmpty());
        }
        for (Object invalid : List.of(42, false, JSONObject.NULL, new JSONObject())) {
            assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
                new JSONObject().put("type", "browser_search").put("query", invalid)));
        }
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "browser_navigate").put("url", "https://example.com").put("newTab", "true")));
    }

    // spec/app/calendar/editor.md, "Story: Write an event"
    @Test public void onlyTheCurrentOwnersDirectGuestFreeCalendarDraftCanSkipReview() throws Exception {
        for (String scenario : List.of("direct", "spoken", "ask-first", "midnight", "fall-back", "review-mode", "workflow", "guests",
            "invites", "stale-turn", "stale-window", "other-message", "other-installation", "no-authority",
            "requires-review", "owner-review", "owner-invite", "edit", "read", "ask-changed-at-claim", "window-changed-at-claim")) {
            FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
            AtomicBoolean ask = new AtomicBoolean(Set.of("ask-first", "midnight", "fall-back").contains(scenario));
            AtomicBoolean current = new AtomicBoolean(!scenario.equals("stale-window"));
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor, ask::get);
            String id = "prop-calendar-" + scenario;
            JSONObject fields = new JSONObject().put("title", "Standup")
                .put("start", "2026-12-10T09:00:00.000Z").put("end", "2026-12-10T10:00:00.000Z")
                .put("timeZone", "UTC");
            if (scenario.equals("ask-first")) fields.put("start", "2026-12-12T23:30:00.000Z").put("end", "2026-12-12T23:45:00.000Z");
            if (scenario.equals("midnight")) fields.put("start", "2026-12-13T07:45:00.000Z").put("end", "2026-12-13T08:15:00.000Z");
            if (scenario.equals("fall-back")) fields.put("start", "2026-11-01T08:30:00.000Z").put("end", "2026-11-01T09:30:00.000Z");
            JSONObject operation = new JSONObject().put("type", "calendar_create_local").put("fields", fields);
            if (scenario.equals("guests")) fields.put("guests", new JSONArray().put("guest@example.test"));
            if (scenario.equals("invites")) operation.put("attendees", new JSONArray().put("guest@example.test"));
            if (scenario.equals("edit")) operation = new JSONObject().put("type", "calendar_edit_local")
                .put("event", new JSONObject().put("title", "Standup"))
                .put("change", new JSONObject().put("time", "11:00"));
            if (scenario.equals("read")) operation = new JSONObject().put("type", "calendar_read_day")
                .put("date", "2026-12-10").put("days", 1);
            JSONObject proposal = proposalJson(id, TEST_DIGEST, TEST_ENROLLMENT_ID, "pending",
                "2026-12-09T19:00:00Z", operation);
            JSONObject payload = proposal.getJSONObject("payload");
            payload.put("requestMessageId", scenario.equals("other-message") ? "previous" : "owner-message");
            if (scenario.equals("other-installation")) payload.put("installationId", "different");
            if (scenario.equals("workflow")) payload.put("workflow", new JSONObject().put("id", "schedule"));

            JSONObject data = new JSONObject().put("state", "pending").put("executed", false)
                .put("proposalId", scenario.equals("no-authority") ? "other" : id);
            if (scenario.equals("requires-review")) data.put("approvalRequired", true).put("awaitingUserInput", true);
            else data.put("approvalRequired", false).put("directRequest", true).put("awaitingDeviceExecution", true);
            var reply = AlphaFilesReply.from(new JSONObject().put("type", "done").put("userMessageId", "owner-message")
                .put("actionResults", new JSONArray().put(new JSONObject().put("action", "PROPOSE_DEVICE_ACTION").put("data", data))));
            var mode = scenario.equals("review-mode") ? AlphaFilesReply.Mode.REVIEW
                : scenario.equals("spoken") ? AlphaFilesReply.Mode.SPOKEN : AlphaFilesReply.Mode.TYPED;
            String prompt = switch (scenario) {
                case "owner-review" -> "Ask me first before opening a draft with no guests";
                case "owner-invite" -> "Create Standup and invite the team with no guests";
                default -> "Open a new calendar event draft titled Alpha QA Cedar tomorrow from 3:30 PM to 3:45 PM with no guests";
            };
            List<RecordedRpc> calls = new ArrayList<>();
            var delegate = fullCapabilitiesApproveRpc(calls, proposal);
            AlphaHeadlessDeviceActionClient.CalendarRequest offered = null;
            if (scenario.equals("edit") || scenario.equals("read")) {
                attachCalendarOrigin(proposal);
                var state = client.ensureEnrolled(delegate, 1L);
                offered = client.calendarRequest("request-1", "chat-a", 1L, state.headers());
            }
            var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(reply, mode,
                () -> !scenario.equals("stale-turn"), current::get, null, ignored -> {},
                AlphaHeadlessDeviceActionClient.calendarPromptAllowsDraft(prompt), offered,
                new AlphaHeadlessDeviceActionClient.CalendarReadSource(() -> true, () -> true));
            AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
                if (path.endsWith("/claim")) {
                    if (scenario.equals("ask-changed-at-claim")) ask.set(true);
                    if (scenario.equals("window-changed-at-claim")) current.set(false);
                }
                return delegate.request(method, path, body, headers);
            };
            AtomicBoolean reviewed = new AtomicBoolean(false);
            AtomicReference<String> card = new AtomicReference<>();
            var result = client.pollAndReviewPendingProposals(rpc, 1L,
                (key, kind, title, detail, approve, cancel, choose) -> {
                    reviewed.set(true);
                    card.set(detail);
                    choose.accept(false);
                }, turn).get(0).get(5, TimeUnit.SECONDS);
            if (scenario.equals("ask-first")) assertTrue(card.get().contains("Dec 12, 2026, 3:30 PM to 3:45 PM GMT-8"));
            if (scenario.equals("midnight")) assertTrue(card.get().contains("Dec 12, 2026, 11:45 PM to Dec 13, 2026, 12:15 AM GMT-8"));
            if (scenario.equals("fall-back")) assertTrue(card.get().contains("1:30 AM GMT-7 to 1:30 AM GMT-8"));
            if (scenario.equals("direct") || scenario.equals("spoken")) {
                assertEquals(scenario, AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, result);
                assertFalse(scenario, reviewed.get());
                assertEquals(scenario, List.of("calendar-create:Standup"), exec.events);
                JSONObject receipt = lastReceipt(calls).getJSONObject("result");
                assertEquals("calendar-draft", receipt.getString("kind"));
                assertEquals("opened", receipt.getString("status"));
            } else if (scenario.endsWith("-at-claim")) {
                assertEquals(scenario, AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE, result);
                assertTrue(scenario, exec.events.isEmpty());
                assertEquals("failed", lastReceipt(calls).getString("outcome"));
            } else {
                assertEquals(scenario, AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER, result);
                assertTrue(scenario, reviewed.get());
                assertTrue(scenario, exec.events.isEmpty());
                assertFalse(scenario, calls.stream().anyMatch(call -> call.path().endsWith("/claim")));
            }
        }
    }

    @Test public void askFirstOffRunsSafeDirectOpensWithoutReviewButStillReviewsMessagesDeletesAndWorkflows() throws Exception {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        AtomicBoolean askFirst = new AtomicBoolean(false);
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> new AlphaHeadlessDeviceActionClient.ResolvedContact("Alex Rivera", "+15550101234", false),
            exec,
            testExecutor,
            askFirst::get
        );

        java.util.concurrent.atomic.AtomicInteger reviewCount = new java.util.concurrent.atomic.AtomicInteger();
        AlphaHeadlessDeviceActionClient.ProposalReviewer failIfReviewed = (title, detail, approve, cancel, choose) -> {
            reviewCount.incrementAndGet();
            choose.accept(false);
        };

        List<RecordedRpc> navCalls = new ArrayList<>();
        JSONObject navProp = proposalJson(
            "prop-direct-nav",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "browser_navigate").put("url", "https://example.com")
        );
        navProp.getJSONObject("payload").put("requestMessageId", "browser-turn");
        var reply = new AlphaFilesReply("browser-turn", Map.of("prop-direct-nav", AlphaFilesReply.Authority.DIRECT));
        var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(reply, AlphaFilesReply.Mode.TYPED,
            () -> true, () -> true, null, ignored -> {});
        var rpc = fullCapabilitiesApproveRpc(navCalls, navProp);
        var headers = client.ensureEnrolled(rpc, 1L).headers();
        var key = AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES;
        assertTrue(client.browserTurnHeaders(headers, turn.mode()).get(key).toString().contains("browser.open-direct.v1"));
        assertFalse(client.browserTurnHeaders(headers, AlphaFilesReply.Mode.REVIEW).get(key).toString().contains("browser.open-direct.v1"));
        assertFalse(headers.get(key).toString().contains("browser.open-direct.v1"));
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED,
            client.pollAndReviewPendingProposals(rpc, 1L,
                (id, kind, title, detail, yes, no, choose) -> failIfReviewed.review(title, detail, yes, no, choose), turn)
                .get(0).get(5, TimeUnit.SECONDS)
        );
        assertEquals(0, reviewCount.get());
        assertTrue(exec.events.contains("browser-open:https://example.com:false"));

        List<RecordedRpc> viewCalls = new ArrayList<>();
        JSONObject viewProp = proposalJson(
            "prop-direct-view",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "open_view").put("view", "calendar")
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(viewCalls, viewProp), 1L, failIfReviewed)
                .get(0).get(5, TimeUnit.SECONDS)
        );
        assertEquals(0, reviewCount.get());
        assertTrue(exec.events.contains("view:calendar"));

        List<RecordedRpc> calCalls = new ArrayList<>();
        JSONObject calProp = proposalJson(
            "prop-direct-cal",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject()
                .put("type", "calendar_create_local")
                .put("fields", new JSONObject()
                    .put("title", "Standup")
                    .put("start", "2026-12-10T09:00:00.000Z")
                    .put("end", "2026-12-10T09:30:00.000Z")
                    .put("timeZone", "America/Los_Angeles"))
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(calCalls, calProp), 1L, failIfReviewed)
                .get(0).get(5, TimeUnit.SECONDS)
        );
        assertEquals(1, reviewCount.get());

        List<RecordedRpc> smsBodyCalls = new ArrayList<>();
        JSONObject smsBodyProp = proposalJson(
            "prop-sms-body-still-asks",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject()
                .put("type", "sms_compose")
                .put("target", new JSONObject().put("kind", "number").put("number", "+15550101234"))
                .put("body", "Meet at 7")
                .put("draft", true)
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(smsBodyCalls, smsBodyProp), 1L, failIfReviewed)
                .get(0).get(5, TimeUnit.SECONDS)
        );
        assertEquals(2, reviewCount.get());

        List<RecordedRpc> deleteCalls = new ArrayList<>();
        JSONObject deleteProp = proposalJson(
            "prop-delete-still-asks",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "contact_delete").put("query", "Alex")
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(deleteCalls, deleteProp), 1L, failIfReviewed)
                .get(0).get(5, TimeUnit.SECONDS)
        );
        assertEquals(3, reviewCount.get());

        List<RecordedRpc> workflowCalls = new ArrayList<>();
        JSONObject workflowProp = proposalJson(
            "prop-workflow-still-asks",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "browser_navigate").put("url", "https://example.org/wf")
        );
        workflowProp.getJSONObject("payload").put("workflow", new JSONObject().put("runId", "run-1"));
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(workflowCalls, workflowProp), 1L, failIfReviewed)
                .get(0).get(5, TimeUnit.SECONDS)
        );
        assertEquals(4, reviewCount.get());

        askFirst.set(true);
        List<RecordedRpc> navAskCalls = new ArrayList<>();
        JSONObject navAskProp = proposalJson(
            "prop-nav-when-ask-on",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "browser_navigate").put("url", "https://example.net")
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(navAskCalls, navAskProp), 1L, failIfReviewed)
                .get(0).get(5, TimeUnit.SECONDS)
        );
        assertEquals(5, reviewCount.get());
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void pollAndReviewPendingProposalsOrdersDescResultsOldestToNewestWithTrackedIds() throws Exception {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        JSONObject oldFill = proposalJson("prop-fill", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending",
            "2026-12-09T19:04:00Z", new JSONObject().put("type", "screen_fill").put("label", "Title").put("value", "Draft"));
        oldFill.getJSONObject("payload").put("requestMessageId", "earlier-turn");
        JSONArray descProposals = new JSONArray()
            .put(proposalJson(
                "prop-newest",
                TEST_DIGEST,
                TEST_ENROLLMENT_ID,
                "pending",
                "2026-12-09T19:05:00Z",
                new JSONObject()
                    .put("type", "calendar_create_local")
                    .put("fields", new JSONObject()
                        .put("title", "Taco Night")
                        .put("start", "2026-12-10T18:00:00.000Z")
                        .put("end", "2026-12-10T19:00:00.000Z")
                        .put("timeZone", "America/Los_Angeles"))
            ))
            .put(oldFill)
            .put(proposalJson(
                "prop-middle",
                TEST_DIGEST,
                TEST_ENROLLMENT_ID,
                "pending",
                "2026-12-09T19:03:00Z",
                new JSONObject()
                    .put("type", "calendar_availability")
                    .put("start", "2026-12-10T18:00:00.000Z")
                    .put("end", "2026-12-10T21:00:00.000Z")
                    .put("timeZone", "America/Los_Angeles")
            ))
            .put(proposalJson("prop-press", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending",
                "2026-12-09T19:02:00Z", new JSONObject().put("type", "screen_press").put("label", "Done")))
            .put(proposalJson(
                "prop-oldest",
                TEST_DIGEST,
                TEST_ENROLLMENT_ID,
                "pending",
                "2026-12-09T19:01:00Z",
                new JSONObject().put("type", "calendar_read_day").put("date", "2026-12-09").put("days", 1)
            ));
        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            try {
                if (AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson(
                        "screen.control.v1",
                        "calendar.draft.v1",
                        "calendar.day-read.v1",
                        "calendar.availability-read.v1"
                    ));
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return okJson(contextJson());
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    return okJson(new JSONObject().put("proposals", descProposals));
                }
                throw new AssertionError("An unreviewed proposal cannot be decided or claimed: " + path);
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            exec,
            testExecutor
        );
        var turn = calendarTurn(client, rpc, descProposals);
        assertEquals(5, AlphaHeadlessDeviceActionClient.parsePendingProposals(descProposals, TEST_ENROLLMENT_ID, exec.now()).size());
        List<String> reviewIds = new ArrayList<>();
        List<String> kinds = new ArrayList<>();
        List<Consumer<Boolean>> pendingChoices = new ArrayList<>();

        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> outcomes =
            client.pollAndReviewPendingProposals(
                rpc,
                1L,
                (reviewId, kind, title, detail, approve, cancel, choose) -> {
                    reviewIds.add(reviewId);
                    kinds.add(kind);
                    pendingChoices.add(choose);
                }, turn
            );
        assertEquals(3, outcomes.size());
        assertEquals(
            List.of(
                "device-proposal:prop-oldest",
                "device-proposal:prop-middle",
                "device-proposal:prop-newest"
            ),
            reviewIds
        );
        assertEquals(List.of("device_action", "device_action", "device_action"), kinds);

        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> duplicatePoll =
            client.pollAndReviewPendingProposals(
                rpc,
                1L,
                (reviewId, kind, title, detail, approve, cancel, choose) -> reviewIds.add(reviewId), turn
            );
        assertTrue(duplicatePoll.isEmpty());
        assertEquals(3, reviewIds.size());

        for (Consumer<Boolean> choose : pendingChoices) {
            choose.accept(null);
        }
        for (CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome> outcome : outcomes) {
            assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNREVIEWED, outcome.get(5, TimeUnit.SECONDS));
        }
    }

    @Test public void pollAndReviewPendingProposalsReversesDescOrderWhenExpiriesTie() throws Exception {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        String tiedExpiry = "2026-12-09T19:05:00Z";
        JSONArray descTied = new JSONArray()
            .put(proposalJson(
                "prop-tied-new",
                TEST_DIGEST,
                TEST_ENROLLMENT_ID,
                "pending",
                tiedExpiry,
                new JSONObject().put("type", "phone_dial").put("target", new JSONObject().put("kind", "number").put("number", "+15550101"))
            ))
            .put(proposalJson(
                "prop-tied-old",
                TEST_DIGEST,
                TEST_ENROLLMENT_ID,
                "pending",
                tiedExpiry,
                new JSONObject().put("type", "calendar_read_day").put("date", "2026-12-09").put("days", 1)
            ));
        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            try {
                if (AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson("phone.dial.v1", "calendar.day-read.v1"));
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return okJson(contextJson());
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    return okJson(new JSONObject().put("proposals", descTied));
                }
                return okJson(new JSONObject().put("digest", TEST_DIGEST));
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            exec,
            testExecutor
        );
        List<String> reviewIds = new ArrayList<>();
        client.pollAndReviewPendingProposals(
            rpc,
            1L,
            (reviewId, kind, title, detail, approve, cancel, choose) -> {
                reviewIds.add(reviewId);
                choose.accept(null);
            }, calendarTurn(client, rpc, descTied)
        );
        assertEquals(List.of("device-proposal:prop-tied-old", "device-proposal:prop-tied-new"), reviewIds);
    }

    @Test public void calendarReadAnswersOnlyItsOwnLiveReviewedTurnAfterARecordedReceipt() throws Exception {
        for (String scenario : List.of("answer", "expired", "decline", "wrong-origin", "no-origin",
                "stale-owner", "wrong-reply", "late-reply", "receipt-refused", "claim-changed", "contradictory", "completion-refused",
                "decision-for-other", "already-rejected", "wrong-key", "bare-claim", "receipt-for-other")) {
            var exec = new FakeDeviceActionExecutor();
            exec.calendarDayResult = new AlphaHeadlessDeviceActionClient.CalendarDayReadResult(
                "read", "UTC", true, List.of(new AlphaHeadlessDeviceActionClient.CalendarDayEvent(
                    "Synthetic meeting", "2026-12-10T17:00:00.000Z", "2026-12-10T17:15:00.000Z", false)));
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor);
            var origin = new JSONObject().put("version", 1).put("requestId", "request-1")
                .put("conversationId", "wrong-origin".equals(scenario) ? "another" : "conversation-1")
                .put("inReplyTo", "message-1");
            var proposal = proposalJson("read-1", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending",
                "2026-12-09T18:10:00Z", new JSONObject().put("type", "calendar_read_day")
                    .put("date", "2026-12-10").put("days", 1));
            attachCalendarOrigin(proposal);
            if (scenario.equals("no-origin")) proposal.remove("readReplyOrigin");
            else proposal.put("readReplyOrigin", origin);
            var terminal = AlphaFilesReply.from(new JSONObject().put("type", "done").put("userMessageId", "message-1")
                .put("actionResults", new JSONArray().put(new JSONObject().put("action", "PROPOSE_DEVICE_ACTION")
                    .put("data", new JSONObject().put("state", "pending").put("proposalId", "read-1")
                        .put("executed", false).put("approvalRequired", true).put("awaitingUserInput", true)))));
            var live = new AtomicBoolean(true);
            var shown = new CompletableFuture<String>();
            var read = new AlphaHeadlessDeviceActionClient.ReadTurn(1L,
                new AlphaHeadlessDeviceActionClient.ReadOrigin("request-1", "conversation-1", "message-1"),
                live::get, shown::complete);
            List<RecordedRpc> calls = new ArrayList<>();
            var base = fullCapabilitiesApproveRpc(calls, proposal);
            var state = client.ensureEnrolled(base, 1L);
            var offered = client.calendarRequest("request-1", "conversation-1", 1L, state.headers());
            assertNotNull(offered);
            var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(terminal, AlphaFilesReply.Mode.NONE,
                live::get, () -> false, null, ignored -> {}, false, offered,
                new AlphaHeadlessDeviceActionClient.CalendarReadSource(live::get, () -> false), read);
            var posted = new ArrayList<JSONObject>();
            AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, bytes, headers) -> {
                try {
                    if (path.endsWith("/read-completion")) {
                        assertEquals("POST", method);
                        assertEquals(AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS + "/read-1/read-completion", path);
                        assertEquals(calls.get(calls.size() - 1).headers(), headers);
                        posted.add(new JSONObject(new String(bytes, StandardCharsets.UTF_8)));
                        if (scenario.equals("late-reply")) live.set(false);
                        if (scenario.equals("completion-refused")) return statusJson(409, new JSONObject());
                        var reply = new JSONObject(origin.toString()).put("messageId", "reply-1").put("text", "Fixture answer");
                        if (scenario.equals("wrong-reply")) reply.put("inReplyTo", "another-message");
                        return okJson(new JSONObject().put("reply", reply));
                    }
                    var result = base.request(method, path, bytes, headers);
                    if (path.endsWith("/decision")) {
                        return okJson(new JSONObject().put("digest", scenario.equals("decision-for-other") ? "wrong" : TEST_DIGEST)
                            .put("proposal", new JSONObject().put("id", "read-1")
                                .put("state", scenario.equals("already-rejected") ? "rejected" : "approved")));
                    }
                    if (!path.endsWith("/claim") && !path.endsWith("/receipt")) return result;
                    if (path.endsWith("/claim") && scenario.equals("bare-claim")) {
                        return okJson(new JSONObject().put("attemptId", "attempt-1"));
                    }
                    if (path.endsWith("/receipt") && scenario.equals("receipt-refused")) return statusJson(409, new JSONObject());
                    var response = new JSONObject(new String(result.join().body(), StandardCharsets.UTF_8));
                    var execution = response.getJSONObject("proposal").getJSONObject("execution");
                    if (path.endsWith("/claim")) {
                        if (scenario.equals("wrong-key")) execution.put("providerIdempotencyKey", "another");
                    } else {
                        if (scenario.equals("claim-changed")) execution.put("attemptId", "other");
                        if (scenario.equals("receipt-for-other")) execution.put("providerIdempotencyKey", "other");
                        if (scenario.equals("contradictory")) execution.getJSONObject("providerReceipt").put("outcome", "failed");
                    }
                    return okJson(response);
                } catch (Exception invalid) {
                    throw new AssertionError(invalid);
                }
            };
            var choice = new AtomicReference<Consumer<Boolean>>();
            var outcomes = client.pollAndReviewPendingProposals(rpc, 1L, (id, kind, title, detail, yes, no, decide) -> {
                assertEquals("Share schedule", yes);
                choice.set(decide);
            }, turn);
            assertTrue(exec.events.isEmpty());
            if (scenario.equals("wrong-origin") || scenario.equals("no-origin")) {
                assertTrue(outcomes.isEmpty());
                assertNull(choice.get());
                assertFalse(shown.isDone());
                assertTrue(posted.isEmpty());
                assertFalse(calls.stream().anyMatch(call -> call.path().endsWith("/claim")));
                continue;
            }
            exec.fixedNow = exec.fixedNow.plusSeconds(scenario.equals("expired") ? 601 : 54);
            if (scenario.equals("stale-owner")) live.set(false);
            assertNotNull(scenario, choice.get());
            choice.get().accept(!scenario.equals("decline"));
            choice.get().accept(true);
            var outcome = outcomes.get(0).get(5, TimeUnit.SECONDS);
            boolean withheld = List.of("expired", "decline", "stale-owner", "decision-for-other",
                "already-rejected", "wrong-key", "bare-claim").contains(scenario);
            assertEquals(scenario, withheld ? List.of() : List.of("calendar-day:2026-12-10:1"), exec.events);
            boolean completed = !withheld && !List.of("receipt-refused", "claim-changed", "contradictory", "receipt-for-other").contains(scenario);
            assertEquals(scenario, completed ? 1 : 0, posted.size());
            if (completed) {
                var hint = posted.get(0);
                assertEquals(7, hint.length());
                assertEquals("read-1", hint.getString("proposalId"));
                assertEquals("attempt-1", hint.getString("attemptId"));
                assertEquals(TEST_DIGEST, hint.getString("digest"));
                assertEquals(read.origin(), AlphaHeadlessDeviceActionClient.ReadOrigin.parse(hint));
                assertFalse(hint.toString().contains("Synthetic meeting"));
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, outcome);
            }
            if (scenario.equals("decline") || !live.get()) assertFalse(shown.isDone());
            else assertEquals(scenario, scenario.equals("answer") ? "Fixture answer" :
                AlphaHeadlessDeviceActionClient.READ_UNCONFIRMED, shown.get(5, TimeUnit.SECONDS));
        }
    }

    static AlphaHeadlessDeviceActionClient.FilesTurn calendarTurn(AlphaHeadlessDeviceActionClient client,
        AlphaHeadlessDeviceActionClient.Rpc rpc, JSONArray proposals) throws Exception {
        var actions = new LinkedHashMap<String, AlphaFilesReply.Authority>();
        for (int i = 0; i < proposals.length(); i++) {
            var proposal = proposals.getJSONObject(i);
            String type = proposal.getJSONObject("payload").getJSONObject("operation").getString("type");
            if (!Set.of("calendar_read_day", "calendar_read_next", "calendar_availability").contains(type)) continue;
            attachCalendarOrigin(proposal);
            actions.put(proposal.getString("id"), AlphaFilesReply.Authority.REVIEW);
        }
        var state = client.ensureEnrolled(rpc, 1L);
        var offered = client.calendarRequest("request-1", "chat-a", 1L, state.headers());
        return new AlphaHeadlessDeviceActionClient.FilesTurn(new AlphaFilesReply("owner-message", Map.copyOf(actions)),
            AlphaFilesReply.Mode.TYPED, () -> true, () -> false, null, ignored -> {}, false, offered,
            new AlphaHeadlessDeviceActionClient.CalendarReadSource(() -> true, () -> true));
    }

    // spec/app/calendar/sharing.md, "The days the owner asked about are read from the calendars Calendar shows, with titles and times alone"
    @Test public void calendarReadsRequireAnExactLiveTurnAndPublishOnlyAfterItsOwnReceipt() throws Exception {
        for (String scenario : List.of("day", "next", "availability", "old-offer", "other-thread", "wrong-capability",
            "stale-authority", "direct-availability", "claim-changed", "omitted-event", "stale-owner", "retired")) {
            boolean availability = scenario.endsWith("availability");
            boolean next = scenario.equals("next") || scenario.equals("omitted-event");
            var window = new JSONObject().put("start", "2026-12-10T16:00:00.000Z").put("end", "2026-12-10T22:00:00.000Z")
                .put("timeZone", "America/Los_Angeles");
            var op = availability ? new JSONObject(window.toString()).put("type", "calendar_availability")
                : next ? new JSONObject().put("type", "calendar_read_next")
                : new JSONObject().put("type", "calendar_read_day").put("date", "2026-12-10");
            String key = "00000000-1234-4abc-9000-000000000001";
            String id = "read-" + scenario;
            var proposal = proposalJson(id, TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z", op);
            var origin = attachCalendarOrigin(proposal).put("requestId", key);
            if (scenario.equals("old-offer")) proposal.remove("readReplyOrigin");
            if (scenario.equals("other-thread")) origin.put("conversationId", "chat-b");
            boolean reviewed = scenario.equals("availability");
            if (!reviewed) proposal.getJSONObject("payload").put("requestMessageId", "owner-message");
            var exec = new FakeDeviceActionExecutor();
            exec.calendarDayResult = new AlphaHeadlessDeviceActionClient.CalendarDayReadResult("read", "UTC", true, List.of());
            exec.calendarNextResult = new AlphaHeadlessDeviceActionClient.CalendarNextReadResult(true,
                "2026-12-09T18:00:00.000Z", "2026-12-16T18:00:00.000Z", "UTC", null);
            exec.reviewedAvailability = new ActionOpenReceipt(true, new JSONObject().put("version", 1)
                .put("kind", "calendar_availability").put("calendarCount", 1).put("status", "free").put("window", window)
                .put("transparentIgnored", 0).put("busy", new JSONArray()).toString(), null);
            var finished = new ArrayList<String>();
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor, () -> false,
                (destination, source, response) -> finished.add(source.requestId() + ":" + source.conversationId() + ":" + source.inReplyTo()));
            var calls = new ArrayList<RecordedRpc>();
            var delegate = fullCapabilitiesApproveRpc(calls, proposal);
            var headers = new LinkedHashMap<>(client.ensureEnrolled(delegate, 1L).headers());
            if (scenario.equals("wrong-capability")) headers.put(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES, "calendar.next-read.v1");
            var session = new ai.alphacompute.alphaphone.AlphaAgentService.Session(1L, "a".repeat(64));
            var request = client.calendarRequest(key, "chat-a", 1L, headers)
                .addressedTo(session, "ai.alphacompute.native.assistant", true, null);
            var authority = reviewed || scenario.equals("stale-authority")
                ? AlphaFilesReply.Authority.REVIEW : AlphaFilesReply.Authority.DIRECT;
            var live = new AtomicBoolean(true);
            var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(new AlphaFilesReply("owner-message", Map.of(id, authority)),
                AlphaFilesReply.Mode.TYPED, live::get, () -> true, null, ignored -> {}, true, request,
                new AlphaHeadlessDeviceActionClient.CalendarReadSource(live::get, live::get));
            var replacement = contextJson().put("subjectUserId", "other-owner");
            AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, sent) -> {
                var response = delegate.request(method, path, body, sent);
                try {
                    if (path.endsWith("/claim") && scenario.equals("claim-changed")) {
                        var changed = new JSONObject(new String(response.join().body(), StandardCharsets.UTF_8));
                        changed.getJSONObject("proposal").getJSONObject("payload").getJSONObject("operation").put("days", 1);
                        return okJson(changed);
                    }
                    if (path.endsWith("/receipt")) {
                        if (scenario.equals("retired") || availability) live.set(false);
                        if (scenario.equals("omitted-event")) {
                            var changed = new JSONObject(new String(response.join().body(), StandardCharsets.UTF_8));
                            var result = changed.getJSONObject("proposal").getJSONObject("execution")
                                .getJSONObject("providerReceipt").getJSONObject("result");
                            result.remove("event");
                            result.put("other", JSONObject.NULL);
                            return okJson(changed);
                        }
                    }
                    if (scenario.equals("stale-owner") && path.equals(AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT)
                        && calls.stream().anyMatch(call -> call.path().endsWith("/receipt"))) return okJson(replacement);
                    if (path.endsWith("/read-completion")) return okJson(new JSONObject());
                    return response;
                } catch (Exception invalid) {
                    throw new AssertionError(invalid);
                }
            };
            var prompted = new AtomicBoolean();
            var batch = client.pollAndReviewPendingProposals(rpc, 1L, (reviewId, kind, title, detail, approve, cancel, choose) -> {
                assertTrue(scenario, prompted.compareAndSet(false, true));
                choose.accept(true);
            }, turn);
            if (Set.of("old-offer", "other-thread", "wrong-capability", "stale-authority", "direct-availability").contains(scenario)) {
                assertTrue(scenario, batch.isEmpty());
                assertFalse(scenario, prompted.get());
                assertTrue(scenario, exec.events.isEmpty());
                assertFalse(scenario, calls.stream().anyMatch(call -> call.method().equals("POST")));
                continue;
            }
            assertTrue(scenario, prompted.get());
            assertEquals(scenario, 1, batch.size());
            boolean applied = Set.of("day", "next", "availability").contains(scenario);
            boolean badClaim = scenario.equals("claim-changed");
            assertEquals(scenario, applied ? AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED
                : badClaim ? AlphaHeadlessDeviceActionClient.ExecutionOutcome.ABORTED : AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN,
                batch.get(0).get(5, TimeUnit.SECONDS));
            testExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertEquals(scenario, badClaim ? 0 : 1, exec.events.size());
            assertEquals(scenario, badClaim ? 0 : 1, calls.stream().filter(c -> c.path().endsWith("/receipt")).count());
            var completions = calls.stream().filter(c -> c.path().endsWith("/read-completion")).toList();
            assertEquals(scenario, applied ? 1 : 0, completions.size());
            if (applied) {
                var body = new JSONObject(completions.get(0).body());
                assertEquals(id, body.getString("proposalId"));
                assertEquals(key, body.getString("requestId"));
                assertEquals("owner-message", body.getString("inReplyTo"));
                assertEquals("chat-a", body.getString("conversationId"));
                assertEquals("attempt-1", body.getString("attemptId"));
            }
            assertEquals(scenario, applied ? List.of(key + ":chat-a:owner-message") : List.of(), finished);
        }
    }

    @Test public void residentDayAndNextKeepTheirReadGuardButDeliverOnlyThroughVerifiedHistory() throws Exception {
        for (var scenario : List.of("missing-visit", "other-origin", "stale-visit", "wrong-decision",
            "after-decision", "after-claim", "edited-history", "day", "next")) {
            var exec = new FakeDeviceActionExecutor();
            var session = new ai.alphacompute.alphaphone.AlphaAgentService.Session(1L, "a".repeat(64));
            exec.calendarSession = session;
            exec.calendarDayResult = new AlphaHeadlessDeviceActionClient.CalendarDayReadResult("read", "UTC", true, List.of());
            exec.calendarNextResult = new AlphaHeadlessDeviceActionClient.CalendarNextReadResult(true,
                "2026-12-09T18:00:00.000Z", "2026-12-16T18:00:00.000Z", "UTC", null);
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor);
            boolean next = scenario.equals("next") || scenario.equals("wrong-decision") || scenario.equals("stale-visit");
            var operation = next ? new JSONObject().put("type", "calendar_read_next")
                : new JSONObject().put("type", "calendar_read_day").put("date", "2026-12-10");
            var proposal = proposalJson("read", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z", operation);
            String key = "00000000-1234-4abc-9000-000000000001";
            var origin = attachCalendarOrigin(proposal).put("requestId", key);
            var calls = new java.util.concurrent.CopyOnWriteArrayList<RecordedRpc>();
            var delegate = fullCapabilitiesApproveRpc(calls, proposal);
            var answers = new ArrayList<String>();
            var offer = client.calendarRequest(key, "chat-a", 1L, client.ensureEnrolled(delegate, 1L).headers());
            var request = offer.forResident(session, "My schedule?", answers::add).confirmedBy(200,
                new JSONObject().put("userMessageId", "owner-message").put("messageId", "first-reply"));
            assertNotNull(request);
            var current = new AtomicBoolean(true);
            var read = new AlphaHeadlessDeviceActionClient.ReadTurn(1L,
                new AlphaHeadlessDeviceActionClient.ReadOrigin(key, scenario.equals("other-origin") ? "chat-b" : "chat-a", "owner-message"),
                current::get, text -> answers.add("unverified channel"));
            var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(
                new AlphaFilesReply("owner-message", Map.of("read", AlphaFilesReply.Authority.REVIEW)),
                AlphaFilesReply.Mode.REVIEW, () -> true, () -> false, null, ignored -> {}, false, request,
                new AlphaHeadlessDeviceActionClient.CalendarReadSource(() -> true, () -> false),
                scenario.equals("missing-visit") ? null : read);
            AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
                try {
                    var result = delegate.request(method, path, body, headers);
                    if (path.endsWith("/decision")) {
                        if (scenario.equals("after-decision")) current.set(false);
                        return okJson(new JSONObject().put("digest", scenario.equals("wrong-decision") ? "other" : TEST_DIGEST)
                            .put("proposal", new JSONObject().put("id", "read").put("state", "approved")));
                    }
                    if (path.endsWith("/claim") && scenario.equals("after-claim")) current.set(false);
                    if (path.endsWith("/read-completion")) {
                        return okJson(new JSONObject().put("reply", new JSONObject(origin.toString())
                            .put("messageId", "answer").put("text", "No meetings")));
                    }
                    if (path.equals("/api/conversations/chat-a/messages?around=answer")) {
                        return okJson(new JSONObject().put("messages", new JSONArray()
                            .put(new JSONObject().put("id", "owner-message").put("clientMessageId", key)
                                .put("role", "user").put("text", scenario.equals("edited-history") ? "Another question" : "My schedule?"))
                            .put(new JSONObject().put("id", "answer").put("role", "assistant").put("text", "No meetings"))));
                    }
                    return result;
                } catch (Exception invalid) {
                    throw new AssertionError(invalid);
                }
            };
            var outcomes = client.pollAndReviewPendingProposals(rpc, 1L, (id, kind, title, detail, yes, no, choose) -> {
                if (scenario.equals("stale-visit")) current.set(false);
                choose.accept(true);
            }, turn);
            boolean noOffer = scenario.equals("missing-visit") || scenario.equals("other-origin");
            assertEquals(scenario, noOffer ? 0 : 1, outcomes.size());
            for (var outcome : outcomes) outcome.get(5, TimeUnit.SECONDS);
            testExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            boolean delivered = scenario.equals("day") || scenario.equals("next");
            boolean applied = delivered || scenario.equals("edited-history");
            assertEquals(scenario, noOffer || scenario.equals("stale-visit") ? 0 : 1,
                calls.stream().filter(c -> c.path().endsWith("/decision")).count());
            assertEquals(scenario, applied || scenario.equals("after-claim") ? 1 : 0,
                calls.stream().filter(c -> c.path().endsWith("/claim")).count());
            assertEquals(scenario, applied ? 1 : 0, exec.events.size());
            assertEquals(scenario, applied ? 1 : 0, calls.stream().filter(c -> c.path().endsWith("/read-completion")).count());
            assertEquals(scenario, applied ? 1 : 0, calls.stream().filter(c -> c.path().endsWith("messages?around=answer")).count());
            assertEquals(scenario, delivered ? List.of("No meetings") : List.of(), answers);
        }
    }

    @Test public void residentAvailabilityPostsOnlyItsOwnConfirmedReceiptAndChecksBothHistoryRows() throws Exception {
        for (var scenario : List.of("delivered", "paged", "lost-session", "owner-changed", "other-receipt",
            "wrong-question", "changed", "redacted", "edited", "duplicate", "missing")) {
            var exec = new FakeDeviceActionExecutor();
            var session = new ai.alphacompute.alphaphone.AlphaAgentService.Session(1L, "a".repeat(64));
            exec.calendarSession = session;
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor);
            var window = new JSONObject().put("start", "2026-12-10T16:00:00.000Z").put("end", "2026-12-10T22:00:00.000Z")
                .put("timeZone", "America/Los_Angeles");
            var op = new JSONObject(window.toString()).put("type", "calendar_availability");
            var proposal = proposalJson("availability", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z", op);
            String key = "00000000-1234-4abc-9000-000000000001";
            var origin = attachCalendarOrigin(proposal).put("requestId", key);
            exec.reviewedAvailability = new ActionOpenReceipt(true, new JSONObject().put("version", 1)
                .put("kind", "calendar_availability").put("calendarCount", 1).put("status", "free").put("window", window)
                .put("transparentIgnored", 0).put("busy", new JSONArray()).toString(), null);
            var calls = new ArrayList<RecordedRpc>();
            var delegate = fullCapabilitiesApproveRpc(calls, proposal);
            var answers = new ArrayList<String>();
            var offer = client.calendarRequest(key, "chat-a", 1L, client.ensureEnrolled(delegate, 1L).headers());
            var request = offer.forResident(session, "Am I free?", answers::add);
            assertNotNull(request);
            assertNull(request.destination().caller());
            assertFalse(request.destination().directAllowed());
            assertNull(offer.forResident(null, "Am I free?", answers::add));
            assertNull(offer.forResident(session, "Am I free?", null));
            var terminal = new JSONObject().put("userMessageId", "owner-message").put("messageId", "first-reply");
            assertNull(request.confirmedBy(202, terminal));
            assertNull(request.confirmedBy(200, new JSONObject(terminal.toString()).put("clientMessageId", "wrong")));
            assertEquals(request, request.confirmedBy(200, terminal));
            var live = new AtomicBoolean(true);
            var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(
                new AlphaFilesReply("owner-message", Map.of("availability", AlphaFilesReply.Authority.REVIEW)),
                AlphaFilesReply.Mode.REVIEW, live::get, () -> false, null, ignored -> {}, false, request,
                new AlphaHeadlessDeviceActionClient.CalendarReadSource(live::get, live::get));
            var answer = new JSONObject(origin.toString()).put("messageId", "answer").put("text", "No conflicts");
            if (scenario.equals("other-receipt")) answer.put("conversationId", "other");
            var user = new JSONObject().put("id", "owner-message").put("role", "user")
                .put("clientMessageId", scenario.equals("wrong-question") ? "elsewhere" : key)
                .put("text", scenario.equals("redacted") ? "[Private information removed]"
                    : scenario.equals("changed") ? "Was I free yesterday?" : "Am I free?");
            var reply = new JSONObject().put("id", "answer").put("role", "assistant")
                .put("text", scenario.equals("edited") ? "Unrelated" : "No conflicts");
            var history = new ArrayList<String>();
            AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
                try {
                    if (path.startsWith("/api/conversations/")) {
                        assertEquals("GET", method);
                        assertTrue(headers.isEmpty());
                        history.add(path);
                        if (scenario.equals("owner-changed")) exec.calendarSession = null;
                        var messages = new JSONArray().put(reply);
                        if (scenario.equals("duplicate")) messages.put(reply);
                        if (!scenario.equals("missing") && (!scenario.equals("paged") || path.endsWith("=owner-message"))) {
                            messages.put(user);
                        }
                        return okJson(new JSONObject().put("messages", messages));
                    }
                    var result = delegate.request(method, path, body, headers);
                    if (path.endsWith("/receipt")) {
                        live.set(false);
                        if (scenario.equals("lost-session")) exec.calendarSession = null;
                    }
                    if (path.endsWith("/read-completion")) return okJson(new JSONObject().put("reply", answer));
                    return result;
                } catch (Exception invalid) {
                    throw new AssertionError(invalid);
                }
            };
            var prompts = new ArrayList<String>();
            var outcomes = client.pollAndReviewPendingProposals(rpc, 1L, (id, kind, title, detail, approve, cancel, choose) -> {
                prompts.add(id);
                choose.accept(true);
            }, turn);
            assertEquals(List.of("device-proposal:availability"), prompts);
            assertEquals(1, outcomes.size());
            assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, outcomes.get(0).get(5, TimeUnit.SECONDS));
            testExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertEquals(1, calls.stream().filter(c -> c.path().endsWith("/receipt")).count());
            assertEquals(scenario, scenario.equals("lost-session") ? 0 : 1,
                calls.stream().filter(c -> c.path().endsWith("/read-completion")).count());
            assertEquals(scenario, Set.of("delivered", "paged").contains(scenario) ? List.of("No conflicts") : List.of(), answers);
            String path = "/api/conversations/chat-a/messages?around=";
            assertEquals(scenario, Set.of("other-receipt", "lost-session").contains(scenario) ? List.of()
                : Set.of("paged", "missing").contains(scenario) ? List.of(path + "answer", path + "owner-message")
                : List.of(path + "answer"), history);
        }
    }

    @Test public void competingCalendarReadsCannotRaceForTheSameRoutedAnswer() throws Exception {
        var exec = new FakeDeviceActionExecutor();
        var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor);
        String key = "00000000-1234-4abc-9000-000000000001";
        var day = proposalJson("day", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T18:09:00Z",
            new JSONObject().put("type", "calendar_read_day").put("date", "2026-12-10"));
        var next = proposalJson("next", "c".repeat(64), TEST_ENROLLMENT_ID, "pending", "2026-12-09T18:09:00Z",
            new JSONObject().put("type", "calendar_read_next"));
        attachCalendarOrigin(day).put("requestId", key);
        var other = attachCalendarOrigin(next).put("requestId", key);
        var calls = new ArrayList<RecordedRpc>();
        var delegate = fullCapabilitiesApproveRpc(calls, day);
        var session = new ai.alphacompute.alphaphone.AlphaAgentService.Session(1L, "a".repeat(64));
        var offered = client.calendarRequest(key, "chat-a", 1L, client.ensureEnrolled(delegate, 1L).headers())
            .addressedTo(session, "ai.alphacompute.os.overlay", false, null);
        var reply = new AlphaFilesReply("owner-message", Map.of("day", AlphaFilesReply.Authority.REVIEW,
            "next", AlphaFilesReply.Authority.REVIEW));
        var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(reply, AlphaFilesReply.Mode.TYPED, () -> true, () -> false,
            null, ignored -> {}, false, offered, new AlphaHeadlessDeviceActionClient.CalendarReadSource(() -> true, () -> true));
        var list = new JSONObject().put("proposals", new JSONArray().put(day).put(next));
        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) ->
            path.equals(AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS) ? okJson(list) : delegate.request(method, path, body, headers);
        var prompted = new ArrayList<String>();
        AlphaHeadlessDeviceActionClient.TrackedProposalReviewer reviewer = (id, kind, title, detail, approve, cancel, choose) -> {
            prompted.add(id);
            choose.accept(null);
        };
        assertTrue(client.pollAndReviewPendingProposals(rpc, 1L, reviewer, turn).isEmpty());
        assertTrue(prompted.isEmpty());
        other.put("requestId", "different");
        assertEquals(1, client.pollAndReviewPendingProposals(rpc, 1L, reviewer, turn).size());
        assertEquals(List.of("device-proposal:day"), prompted);
        assertTrue(exec.events.isEmpty());
        assertFalse(calls.stream().anyMatch(c -> c.method().equals("POST")));
    }

    @Test public void onlyTransportLossCanRecoverOneIdenticalCompletionFromAnUnchangedSettledRead() throws Exception {
        for (String scenario : List.of("received", "lost-twice", "refused", "http", "restart", "owner", "enrollment", "locked",
            "expired", "deadline", "missing", "duplicate", "changed-attempt", "changed-receipt", "changed-operation", "retired")) {
            var exec = new FakeDeviceActionExecutor();
            exec.calendarDayResult = new AlphaHeadlessDeviceActionClient.CalendarDayReadResult("read", "UTC", true, List.of());
            var session = new ai.alphacompute.alphaphone.AlphaAgentService.Session(1L, "a".repeat(64));
            exec.calendarSession = session;
            var delivered = new ArrayList<String>();
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor, () -> true,
                (destination, origin, reply) -> delivered.add(new String(reply.body(), StandardCharsets.UTF_8)));
            String key = "00000000-1234-4abc-9000-000000000001";
            String expiry = scenario.equals("deadline") ? "2026-12-09T18:20:00Z" : "2026-12-09T18:09:00Z";
            var proposal = proposalJson("day", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", expiry,
                new JSONObject().put("type", "calendar_read_day").put("date", "2026-12-10"));
            var origin = attachCalendarOrigin(proposal).put("requestId", key);
            var answer = new JSONObject().put("reply", new JSONObject(origin.toString()).put("messageId", "reply-id").put("text", "No events"));
            var calls = new ArrayList<RecordedRpc>();
            var delegate = fullCapabilitiesApproveRpc(calls, proposal);
            var request = client.calendarRequest(key, "chat-a", 1L, client.ensureEnrolled(delegate, 1L).headers())
                .addressedTo(session, "ai.alphacompute.native.assistant", false, null);
            var live = new AtomicBoolean(true);
            var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(
                new AlphaFilesReply("owner-message", Map.of("day", AlphaFilesReply.Authority.REVIEW)),
                AlphaFilesReply.Mode.TYPED, live::get, () -> false, null, ignored -> {}, false, request,
                new AlphaHeadlessDeviceActionClient.CalendarReadSource(live::get, () -> false));
            var saved = new AtomicReference<JSONObject>();
            var lost = new AtomicBoolean();
            AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
                var response = delegate.request(method, path, body, headers);
                try {
                    if (path.endsWith("/receipt")) {
                        var result = new JSONObject(new String(response.join().body(), StandardCharsets.UTF_8));
                        var row = result.getJSONObject("proposal").put("createdAt", "2026-12-09T17:59:00Z");
                        row.getJSONObject("execution").put("dispatchStartedAt", "2026-12-09T18:00:00Z");
                        var applied = okJson(result);
                        saved.set(row.put("digest", TEST_DIGEST));
                        return applied;
                    }
                    if (path.endsWith("/read-completion")) {
                        if (scenario.equals("http")) return statusJson(503, new JSONObject());
                        if (lost.getAndSet(true) && !scenario.equals("lost-twice")) return okJson(answer);
                        if (scenario.equals("expired")) exec.fixedNow = Instant.parse("2026-12-09T18:09:00Z");
                        var code = switch (scenario) {
                            case "restart" -> FailCode.RESTARTED;
                            case "refused" -> FailCode.ROUTE_REFUSED;
                            default -> FailCode.BROKEN;
                        };
                        return CompletableFuture.failedFuture(new AgentChannel.Unanswered(Outcome.failed(code)));
                    }
                    if (lost.get() && path.equals(AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT) && scenario.equals("enrollment")) {
                        return okJson(contextJson().put("enrollmentId", "new"));
                    }
                    if (lost.get() && path.equals(AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS)) {
                        var row = saved.get();
                        var rows = new JSONArray().put(row);
                        switch (scenario) {
                            case "missing" -> rows = new JSONArray();
                            case "duplicate" -> rows.put(row);
                            case "owner" -> exec.calendarSession = new ai.alphacompute.alphaphone.AlphaAgentService.Session(1L, "b".repeat(64));
                            case "locked" -> exec.calendarSession = null;
                            case "retired" -> live.set(false);
                            case "deadline" -> exec.fixedNow = Instant.parse("2026-12-09T18:10:00Z");
                            case "changed-attempt" -> row.getJSONObject("execution").put("attemptId", "other");
                            case "changed-receipt" -> row.getJSONObject("execution").getJSONObject("providerReceipt")
                                .getJSONObject("result").put("complete", false);
                            case "changed-operation" -> row.getJSONObject("payload").getJSONObject("operation").put("date", "2026-12-11");
                        }
                        return okJson(new JSONObject().put("proposals", rows));
                    }
                    return response;
                } catch (Exception invalid) {
                    throw new AssertionError(invalid);
                }
            };
            var batch = client.pollAndReviewPendingProposals(rpc, 1L, (id, kind, title, detail, approve, cancel, choose) -> choose.accept(true), turn);
            assertEquals(scenario, AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, batch.get(0).get(5, TimeUnit.SECONDS));
            testExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            testExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertEquals(scenario, List.of("calendar-day:2026-12-10:1"), exec.events);
            for (String path : List.of("/decision", "/claim", "/receipt")) {
                assertEquals(scenario, 1, calls.stream().filter(c -> c.path().endsWith(path)).count());
            }
            var replies = calls.stream().filter(c -> c.path().endsWith("/read-completion")).toList();
            boolean retried = scenario.equals("received") || scenario.equals("lost-twice");
            assertEquals(scenario, retried ? 2 : 1, replies.size());
            if (retried) assertEquals(replies.get(0), replies.get(1));
            assertEquals(scenario, scenario.equals("received") ? List.of(answer.toString()) : List.of(), delivered);
        }
    }

    @Test public void calendarReadsNeedTheCurrentVisibleOwnerBeforeApprovalAndAgainAfterClaim() throws Exception {
        for (String loss : List.of("absent", "sensitive", "hidden", "elsewhere", "before-choice", "claim", "stale-account", "after-read")) {
            var exec = new FakeDeviceActionExecutor();
            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, query -> null, exec, testExecutor);
            var calls = new ArrayList<RecordedRpc>();
            var shown = new AtomicBoolean(!loss.equals("hidden"));
            var op = new JSONObject().put("type", "calendar_availability")
                .put("start", "2026-12-10T16:00:00.000Z").put("end", "2026-12-10T22:00:00.000Z")
                .put("timeZone", "America/Los_Angeles");
            if (loss.equals("after-read")) {
                op = new JSONObject().put("type", "calendar_read_day").put("date", "2026-12-10").put("days", 1);
                exec.calendarDayResult = new AlphaHeadlessDeviceActionClient.CalendarDayReadResult("read", "UTC", true, List.of());
            }
            var proposal = proposalJson("guard-" + loss, TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z", op);
            var delegate = fullCapabilitiesApproveRpc(calls, proposal);
            var valid = calendarTurn(client, delegate, new JSONArray().put(proposal));
            var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(valid.reply(),
                AlphaFilesReply.Mode.NONE, () -> !loss.equals("sensitive"), () -> false, null, ignored -> {}, false, valid.calendarRequest(),
                new AlphaHeadlessDeviceActionClient.CalendarReadSource(shown::get, () -> !loss.equals("elsewhere")));
            AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
                if (path.endsWith("/claim") && loss.equals("claim")) shown.set(false);
                if (AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    if (loss.equals("after-read") && !exec.events.isEmpty()) shown.set(false);
                    if (loss.equals("stale-account") && calls.stream().anyMatch(c -> c.path().endsWith("/claim"))) return null;
                }
                return delegate.request(method, path, body, headers);
            };
            var batch = client.pollAndReviewPendingProposals(rpc, 1L, (key, kind, t, d, a, c, choose) -> {
                if (loss.equals("before-choice")) shown.set(false);
                choose.accept(true);
            }, loss.equals("absent") ? null : turn);
            if (List.of("absent", "sensitive", "hidden", "elsewhere").contains(loss)) {
                assertTrue(loss, batch.isEmpty());
            } else if (loss.equals("before-choice")) {
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNREVIEWED, batch.get(0).get(5, TimeUnit.SECONDS));
            } else {
                assertEquals(loss, AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE, batch.get(0).get(5, TimeUnit.SECONDS));
                assertFalse(loss, lastReceipt(calls).has("result"));
            }
            assertEquals(loss, loss.equals("after-read"), !exec.events.isEmpty());
        }
    }

    private static JSONObject lastReceipt(List<RecordedRpc> calls) throws Exception {
        int i = calls.size() - 1;
        while (i >= 0 && AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(calls.get(i).path())) i--;
        RecordedRpc call = calls.get(i);
        assertTrue(call.path().endsWith("/receipt"));
        return new JSONObject(call.body()).getJSONObject("receipt");
    }

    private static AlphaHeadlessDeviceActionClient.Rpc fullCapabilitiesApproveRpc(
        List<RecordedRpc> calls,
        JSONObject proposalObj
    ) {
        String[] caps = new String[] {
            "sms.compose.v1", "sms.compose.v2", "messages.recent-read.v1",
            "sms.latest-sender.v1", "sms.latest-sender.v2",
            "phone.keypad.v1", "phone.dial.v1", "contacts.lookup.v1", "calls.recent-read.v1",
            "views.telephony.v1",
            "contacts.show.v1", "contacts.draft.v1", "contacts.write.v1", "contacts.write.v2",
            "calendar.draft.v1", "calendar.edit-draft.v1", "calendar.day-read.v1",
            "calendar.next-read.v1", "calendar.availability-read.v1",
            "browser.open-new-tab.v1", "browser.search.v1", "browser.open-direct.v1"
        };
        return approveRpcWithCaps(calls, proposalObj, caps);
    }

    private static AlphaHeadlessDeviceActionClient.Rpc standardApproveRpc(List<RecordedRpc> calls, JSONObject proposalObj) {
        return approveRpcWithCaps(calls, proposalObj, new String[] { "sms.compose.v1", "sms.compose.v2" });
    }

    private static AlphaHeadlessDeviceActionClient.Rpc approveRpcWithCaps(
        List<RecordedRpc> calls,
        JSONObject proposalObj,
        String[] caps
    ) {
        return (method, path, body, headers) -> {
            String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
            calls.add(new RecordedRpc(method, path, text, new LinkedHashMap<>(headers)));
            try {
                if (AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson(caps));
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return okJson(contextJson());
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    return okJson(new JSONObject().put("proposals", new JSONArray().put(proposalObj)));
                }
                if (path.endsWith("/decision")) {
                    return okJson(new JSONObject().put("digest", TEST_DIGEST));
                }
                if (proposalObj.has("readReplyOrigin") && (path.endsWith("/claim") || path.endsWith("/receipt"))) {
                    var claimed = new JSONObject(proposalObj.toString());
                    claimed.remove("readReplyOrigin");
                    claimed.remove("digest");
                    var execution = new JSONObject().put("attemptId", "attempt-1")
                        .put("providerIdempotencyKey", claimed.getString("id")).put("dispatchStartedAt", "2026-12-09T18:59:01Z");
                    var receipt = new JSONObject(text).optJSONObject("receipt");
                    if (receipt != null) execution.put("providerReceipt", receipt);
                    claimed.put("state", receipt == null ? "executing" : "done").put("execution", execution);
                    return okJson(new JSONObject().put("digest", TEST_DIGEST).put("proposal", claimed));
                }
                if (path.endsWith("/claim")) {
                    return okJson(new JSONObject()
                        .put("digest", TEST_DIGEST)
                        .put("proposal", new JSONObject()
                            .put("execution", new JSONObject().put("attemptId", "attempt-1"))));
                }
                if (path.endsWith("/receipt")) {
                    return okJson(new JSONObject().put("digest", TEST_DIGEST));
                }
                return statusJson(404, new JSONObject());
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };
    }

    @Test public void ensureEnrolledNegotiatesCalendarLocalDeleteCapabilitiesWhenOffered() throws Exception {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        List<RecordedRpc> calls = new ArrayList<>();
        String[] serverCaps = new String[] {
            "calendar.draft.v1", "calendar.edit-draft.v1", "calendar.day-read.v1",
            "calendar.next-read.v1", "calendar.availability-read.v1",
            "calendar.local-event.v1", "device.named-target.v1"
        };
        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
            calls.add(new RecordedRpc(method, path, text, new LinkedHashMap<>(headers)));
            try {
                if (AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson(serverCaps));
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return statusJson(401, new JSONObject().put("error", "device_unauthorized"));
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_REGISTER.equals(path)) {
                    return okJson(new JSONObject()
                        .put("installationId", TEST_AGENT_ID)
                        .put("enrollmentId", TEST_ENROLLMENT_ID));
                }
                return statusJson(404, new JSONObject());
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };

        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY, query -> null, exec, testExecutor
        );
        AlphaHeadlessDeviceActionClient.EnrollmentState state = client.ensureEnrolled(rpc, 9L);
        assertNotNull(state);
        assertTrue(state.capabilities().contains("calendar.local-event.v1"));
        assertTrue(state.capabilities().contains("device.named-target.v1"));
    }

    @Test public void calendarNamedDeleteRequiresReviewCardAndPostsOwnerChosenNoMatchOrNotDispatched() throws Exception {
        var req = ai.alphacompute.ipc.AlphaCalendarDelete.parse(
            "{\"type\":\"calendar_named\",\"action\":\"delete\",\"name\":\"Dentist\",\"date\":\"2026-12-15\",\"time\":\"18:00\"}"
        );
        assertNotNull(req);
        String chosenJson = req.ownerChosenResult(
            "dev-cal-1",
            ai.alphacompute.ipc.AlphaCalendarDelete.sha256Hex("src"),
            "dev-101",
            ai.alphacompute.ipc.AlphaCalendarDelete.sha256Hex("ev")
        );
        assertNotNull(chosenJson);

        for (String scenario : List.of("owner-chosen", "no-match", "cancelled", "timeout")) {
            FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
            exec.calendarDeleteReply = switch (scenario) {
                case "timeout" -> new ActionOpenReceipt(false, null, "Timeout");
                case "owner-chosen" -> new ActionOpenReceipt(true, chosenJson, null);
                case "no-match" -> new ActionOpenReceipt(true, req.noMatchResult(), null);
                default -> new ActionOpenReceipt(false, null, "RouteRefused");
            };
            List<RecordedRpc> calls = new ArrayList<>();
            JSONObject op = new JSONObject(req.payload());
            JSONObject proposalObj = proposalJson("prop-del-" + scenario, TEST_DIGEST, TEST_ENROLLMENT_ID,
                "pending", "2099-01-01T00:00:00Z", op);
            var rpc = approveRpcWithCaps(calls, proposalObj, new String[] {
                "calendar.local-event.v1", "device.named-target.v1"
            });

            // Ask-before-acting OFF must STILL show a review card for delete!
            AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
                slot -> TEST_KEY, query -> null, exec, testExecutor, () -> false
            );
            List<String> reviewedTitles = new ArrayList<>();
            List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> outcomes =
                client.pollAndReviewPendingProposals(rpc, 1L, (title, detail, approveLabel, cancelLabel, choose) -> {
                    reviewedTitles.add(title);
                    assertTrue(detail.contains("Dentist"));
                    assertTrue(detail.contains("2026-12-15"));
                    assertTrue(detail.contains("18:00"));
                    assertEquals("Open Calendar", approveLabel);
                    choose.accept(true);
                });
            assertEquals(1, outcomes.size());
            var outcome = outcomes.get(0).get(5, TimeUnit.SECONDS);
            assertEquals(List.of("Delete calendar event?"), reviewedTitles);
            JSONObject receipt = lastReceipt(calls);
            if ("timeout".equals(scenario)) {
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN, outcome);
                assertEquals("unknown", receipt.getString("outcome"));
                assertFalse(receipt.has("code"));
            } else if ("cancelled".equals(scenario)) {
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE, outcome);
                assertEquals("failed", receipt.getString("outcome"));
                assertEquals("DEVICE_NOT_DISPATCHED", receipt.getString("code"));
            } else {
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, outcome);
                assertEquals("applied", receipt.getString("outcome"));
                assertEquals(scenario, receipt.getJSONObject("result").getString("basis"));
            }
        }
    }

    @Test public void calendarReadDayCompletionFollowUpOffersFreshNamedDeleteCardAndSkipsStaleOnes() throws Exception {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        exec.calendarSession = new ai.alphacompute.alphaphone.AlphaAgentService.Session(7L, "a".repeat(64));
        exec.calendarDayResult = new AlphaHeadlessDeviceActionClient.CalendarDayReadResult(
            "read",
            "America/Los_Angeles",
            true,
            List.of(new AlphaHeadlessDeviceActionClient.CalendarDayEvent(
                "Dentist", "2026-12-15T18:00:00.000Z", "2026-12-15T19:00:00.000Z", false
            ))
        );
        var deleteReq = ai.alphacompute.ipc.AlphaCalendarDelete.parse(
            "{\"type\":\"calendar_named\",\"action\":\"delete\",\"name\":\"Dentist\",\"date\":\"2026-12-15\",\"time\":\"18:00\"}"
        );
        assertNotNull(deleteReq);
        exec.calendarDeleteReply = new ActionOpenReceipt(true, deleteReq.ownerChosenResult(
            "dev-cal-1",
            ai.alphacompute.ipc.AlphaCalendarDelete.sha256Hex("src"),
            "dev-101",
            ai.alphacompute.ipc.AlphaCalendarDelete.sha256Hex("ev")
        ), null);

        String reqId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee";
        JSONObject dayProposal = new JSONObject()
            .put("id", "prop-day-read")
            .put("action", "device_action")
            .put("agentId", TEST_AGENT_ID)
            .put("requestedBy", TEST_AGENT_ID)
            .put("subjectUserId", TEST_IDENTITY_ID)
            .put("digest", TEST_DIGEST)
            .put("state", "pending")
            .put("expiresAt", "2099-01-01T00:00:00Z")
            .put("readReplyOrigin", new JSONObject()
                .put("version", 1)
                .put("requestId", reqId)
                .put("conversationId", "11111111-2222-4333-8444-555555555555")
                .put("inReplyTo", "user-msg-1"))
            .put("payload", new JSONObject()
                .put("action", "device_action")
                .put("version", 1)
                .put("installationId", TEST_AGENT_ID)
                .put("enrollmentId", TEST_ENROLLMENT_ID)
                .put("requestMessageId", "user-msg-1")
                .put("operation", new JSONObject()
                    .put("type", "calendar_read_day")
                    .put("date", "2026-12-15")));
        JSONObject staleDelete = proposalJson("prop-stale-del", TEST_DIGEST, TEST_ENROLLMENT_ID,
            "pending", "2099-01-01T00:00:00Z", new JSONObject()
                .put("type", "calendar_named").put("action", "delete").put("name", "Old Event"));
        JSONObject otherThreadDelete = proposalJson("prop-other-thread-del", TEST_DIGEST, TEST_ENROLLMENT_ID,
            "pending", "2099-01-01T00:00:00Z", new JSONObject()
                .put("type", "calendar_named").put("action", "delete").put("name", "Other Thread Event"))
            .put("readReplyOrigin", new JSONObject()
                .put("version", 1)
                .put("requestId", "bbbbbbbb-bbbb-4ccc-8ddd-eeeeeeeeeeee")
                .put("conversationId", "99999999-2222-4333-8444-555555555555")
                .put("inReplyTo", "other-user-msg"));
        otherThreadDelete.getJSONObject("payload").put("requestMessageId", "other-user-msg");
        JSONObject freshDelete = proposalJson("prop-fresh-del", TEST_DIGEST, TEST_ENROLLMENT_ID,
            "pending", "2099-01-01T00:00:00Z", new JSONObject(deleteReq.payload()));

        java.util.concurrent.atomic.AtomicBoolean followUpCreated = new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.CountDownLatch deleteApplied = new java.util.concurrent.CountDownLatch(1);
        List<String> reviewedProposalIds = java.util.Collections.synchronizedList(new ArrayList<>());

        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
            try {
                if (AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson("calendar.day-read.v1", "calendar.local-event.v1", "device.named-target.v1"));
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return okJson(contextJson());
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    JSONArray list = new JSONArray().put(staleDelete);
                    if (!followUpCreated.get()) {
                        list.put(dayProposal);
                    } else {
                        list.put(otherThreadDelete);
                        list.put(freshDelete);
                    }
                    return okJson(new JSONObject().put("proposals", list));
                }
                if (path.endsWith("/decision")) {
                    return okJson(new JSONObject().put("digest", TEST_DIGEST));
                }
                if (path.endsWith("/claim")) {
                    if (path.contains("prop-day-read")) {
                        var claimed = new JSONObject(dayProposal.toString());
                        claimed.remove("readReplyOrigin");
                        claimed.remove("digest");
                        claimed.put("state", "executing").put("execution", new JSONObject()
                            .put("attemptId", "attempt-day")
                            .put("providerIdempotencyKey", "prop-day-read")
                            .put("dispatchStartedAt", "2026-12-15T17:00:00Z"));
                        return okJson(new JSONObject().put("digest", TEST_DIGEST).put("proposal", claimed));
                    }
                    return okJson(new JSONObject().put("digest", TEST_DIGEST).put("proposal",
                        new JSONObject().put("execution", new JSONObject().put("attemptId", "attempt-del"))));
                }
                if (path.endsWith("/receipt")) {
                    if (path.contains("prop-day-read")) {
                        var done = new JSONObject(dayProposal.toString());
                        done.remove("readReplyOrigin");
                        done.remove("digest");
                        var receipt = new JSONObject(text).getJSONObject("receipt");
                        done.put("state", "done").put("execution", new JSONObject()
                            .put("attemptId", "attempt-day")
                            .put("providerIdempotencyKey", "prop-day-read")
                            .put("dispatchStartedAt", "2026-12-15T17:00:00Z")
                            .put("providerReceipt", receipt));
                        return okJson(new JSONObject().put("digest", TEST_DIGEST).put("proposal", done));
                    }
                    if (path.contains("prop-fresh-del")) {
                        deleteApplied.countDown();
                    }
                    return okJson(new JSONObject().put("digest", TEST_DIGEST));
                }
                if (path.endsWith("/read-completion")) {
                    followUpCreated.set(true);
                    return okJson(new JSONObject().put("reply", new JSONObject()
                        .put("version", 1)
                        .put("messageId", "reply-msg-1")
                        .put("requestId", reqId)
                        .put("conversationId", "11111111-2222-4333-8444-555555555555")
                        .put("inReplyTo", "user-msg-1")
                        .put("text", "Review deleting Dentist on your phone.")));
                }
                return statusJson(404, new JSONObject());
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };

        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY, query -> null, exec, testExecutor, () -> false, (dest, origin, resp) -> {}
        );
        var enrolled = client.ensureEnrolled(rpc, 7L);
        assertNotNull(enrolled);
        var calReq = client.calendarRequest(reqId, "11111111-2222-4333-8444-555555555555", 7L, enrolled.headers())
            .addressedTo(exec.calendarSession, "ai.alphacompute.native.assistant", true, () -> true);
        var reply = AlphaFilesReply.from(new JSONObject()
            .put("userMessageId", "user-msg-1")
            .put("actionResults", new JSONArray().put(new JSONObject()
                .put("action", "PROPOSE_DEVICE_ACTION")
                .put("data", new JSONObject()
                    .put("proposalId", "prop-day-read")
                    .put("state", "pending")
                    .put("executed", false)
                    .put("approvalRequired", false)
                    .put("directRequest", true)
                    .put("awaitingDeviceExecution", true)
                    .put("awaitingUserInput", false)))));
        var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(
            reply, AlphaFilesReply.Mode.TYPED, () -> true, () -> true, null, ignored -> {}, true,
            calReq, new AlphaHeadlessDeviceActionClient.CalendarReadSource(() -> true, () -> true),
            null, null, "11111111-2222-4333-8444-555555555555", "user-msg-1"
        );
        var outcomes = client.pollAndReviewPendingProposals(rpc, 7L,
            (reviewId, kind, title, detail, approveLabel, cancelLabel, choose) -> {
                reviewedProposalIds.add(reviewId);
                choose.accept(true);
            }, turn);
        assertEquals(1, outcomes.size());
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, outcomes.get(0).get(5, TimeUnit.SECONDS));
        assertTrue(deleteApplied.await(5, TimeUnit.SECONDS));
        assertEquals(List.of("device-proposal:prop-day-read", "device-proposal:prop-fresh-del"), reviewedProposalIds);
    }

    private static JSONObject capabilitiesJson(String... caps) throws Exception {
        JSONArray array = new JSONArray();
        for (String cap : caps) {
            array.put(cap);
        }
        return new JSONObject()
            .put("protocol", 1)
            .put("agentId", TEST_AGENT_ID)
            .put("identityId", TEST_IDENTITY_ID)
            .put("deviceActions", new JSONObject()
                .put("protocol", 1)
                .put("capabilities", array));
    }

    private static JSONObject contextJson() throws Exception {
        return new JSONObject()
            .put("agentId", TEST_AGENT_ID)
            .put("installationId", TEST_AGENT_ID)
            .put("subjectUserId", TEST_IDENTITY_ID)
            .put("enrollmentId", TEST_ENROLLMENT_ID);
    }

    private static JSONObject proposalJson(
        String id,
        String digest,
        String enrollmentId,
        String state,
        String expiresAt,
        JSONObject operation
    ) throws Exception {
        return new JSONObject()
            .put("id", id)
            .put("digest", digest)
            .put("state", state)
            .put("expiresAt", expiresAt)
            .put("payload", new JSONObject()
                .put("action", "device_action")
                .put("version", 1)
                .put("installationId", TEST_AGENT_ID)
                .put("enrollmentId", enrollmentId)
                .put("operation", operation));
    }

    @Test public void browserHistoryTabsShowAndFindNegotiateParseAndExecute() throws Exception {
        var exec = new FakeDeviceActionExecutor();
        var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, ignored -> null, exec, testExecutor, () -> true);
        Set<String> offered = Set.of("browser.history.v1", "browser.tabs.show.v1", "browser.find.v1");
        List<String> negotiated = client.computeNegotiatedCapabilities(offered);
        assertEquals(List.of("browser.tabs.show.v1", "browser.find.v1", "browser.history.v1"), negotiated);
        exec.installedApps.remove("browser");
        assertTrue(client.computeNegotiatedCapabilities(offered).isEmpty());
        exec.installedApps.add("browser");

        assertTrue(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "browser_tabs_show")) instanceof AlphaHeadlessDeviceActionClient.BrowserTabsShowOperation);
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "browser_tabs_show").put("extra", true)));

        var find = (AlphaHeadlessDeviceActionClient.BrowserFindOperation) AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "browser_find").put("text", "  Eaton  "));
        assertNotNull(find);
        assertEquals("Eaton", find.text());
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(new JSONObject().put("type", "browser_find")));
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(new JSONObject().put("type", "browser_find").put("text", "   ")));
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(new JSONObject().put("type", "browser_find").put("text", "a".repeat(257))));
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(new JSONObject().put("type", "browser_find").put("text", "a\nb")));
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(new JSONObject().put("type", "browser_find").put("text", "ok").put("extra", 1)));

        for (String action : List.of("back", "forward", "reload", "stop")) {
            var hist = (AlphaHeadlessDeviceActionClient.BrowserHistoryOperation) AlphaHeadlessDeviceActionClient.parseDeviceOperation(
                new JSONObject().put("type", "browser_history").put("action", action));
            assertNotNull(action, hist);
            assertEquals(action, hist.action());
            assertEquals("alpha://browser/" + action, AlphaHeadlessDeviceActionClient.buildBrowserHistoryUri(action));
        }
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(new JSONObject().put("type", "browser_history").put("action", "home")));
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(new JSONObject().put("type", "browser_history").put("action", "back").put("extra", 1)));
        assertEquals("alpha://browser/tabs", AlphaHeadlessDeviceActionClient.buildBrowserTabsUri());
        assertEquals("alpha://browser/find?q=felines%20page", AlphaHeadlessDeviceActionClient.buildBrowserFindUri("felines page"));

        List<JSONObject> ops = List.of(
            new JSONObject().put("type", "browser_history").put("action", "back"),
            new JSONObject().put("type", "browser_tabs_show"),
            new JSONObject().put("type", "browser_find").put("text", "Eaton")
        );
        List<String> expectedEvents = List.of("browser-history:back", "browser-tabs-show:1", "browser-find:Eaton");
        for (int i = 0; i < ops.size(); i++) {
            var runExec = new FakeDeviceActionExecutor();
            var runClient = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, ignored -> null, runExec, testExecutor, () -> true);
            var trace = new ArrayList<RecordedRpc>();
            var row = proposalJson("brw-" + i, TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z", ops.get(i));
            var rpc = approveRpcWithCaps(trace, row, new String[] { "browser.history.v1", "browser.tabs.show.v1", "browser.find.v1" });
            var results = runClient.pollAndReviewPendingProposals(rpc, 1L,
                (review, kind, title, detail, yes, no, choose) -> choose.accept(true));
            assertEquals(1, results.size());
            assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, results.get(0).get(5, TimeUnit.SECONDS));
            assertEquals(List.of(expectedEvents.get(i)), runExec.events);
            assertFalse(lastReceipt(trace).has("result"));
        }
    }

    @Test public void idleStaleEnrollmentRefreshesToAddFilesBrowserWithoutAutoGrantingOwnerControls() throws Exception {
        var exec = new FakeDeviceActionExecutor();
        exec.installedApps.clear();
        exec.installedApps.addAll(List.of("messages", "files", "notes"));
        exec.display = true;
        exec.viewOpen = false;
        exec.telephonyReads = false;
        exec.contactWrites = false;
        exec.calendarReads = false;

        var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, ignored -> null, exec, testExecutor, () -> true);
        List<String> registered = new ArrayList<>(List.of("sms.compose.v1"));
        List<String> registeredBodyCaps = new ArrayList<>();
        AtomicBoolean revoked = new AtomicBoolean(false);
        List<String> paths = new ArrayList<>();

        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            paths.add(method + " " + path);
            try {
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(new JSONObject()
                        .put("protocol", 1)
                        .put("agentId", TEST_AGENT_ID)
                        .put("identityId", TEST_IDENTITY_ID)
                        .put("deviceActions", new JSONObject().put("protocol", 1).put("capabilities", new JSONArray(
                            List.of("sms.compose.v1", "files.browser.v1", "notes.organize.v1", "system.controls.v1")
                        ))));
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    if (revoked.get()) return statusJson(401, new JSONObject().put("error", "device_unauthorized"));
                    JSONObject ctx = new JSONObject()
                        .put("agentId", TEST_AGENT_ID)
                        .put("installationId", TEST_AGENT_ID)
                        .put("subjectUserId", TEST_IDENTITY_ID)
                        .put("enrollmentId", TEST_ENROLLMENT_ID);
                    if ("registered-capabilities-v1".equals(headers.get("x-eliza-device-context"))) {
                        ctx.put("registeredCapabilities", new JSONArray(registered));
                    }
                    return okJson(ctx);
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    return okJson(new JSONObject().put("proposals", new JSONArray()));
                }
                if ("POST".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_REVOKE.equals(path)) {
                    revoked.set(true);
                    return okJson(new JSONObject().put("revoked", true));
                }
                if ("POST".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_REGISTER.equals(path)) {
                    revoked.set(false);
                    JSONObject parsed = new JSONObject(new String(body, StandardCharsets.UTF_8));
                    JSONArray bodyCaps = parsed.getJSONArray("capabilities");
                    registered.clear();
                    registeredBodyCaps.clear();
                    for (int i = 0; i < bodyCaps.length(); i++) {
                        String c = bodyCaps.getString(i).trim();
                        if (!c.isEmpty()) {
                            registered.add(c);
                            registeredBodyCaps.add(c);
                        }
                    }
                    String capHeader = String.valueOf(headers.get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES));
                    assertFalse(capHeader.contains("notes.organize.v1"));
                    assertFalse(capHeader.contains("system.controls.v1"));
                    return okJson(new JSONObject()
                        .put("agentId", TEST_AGENT_ID)
                        .put("installationId", TEST_AGENT_ID)
                        .put("subjectUserId", TEST_IDENTITY_ID)
                        .put("enrollmentId", "enroll-refreshed"));
                }
                return statusJson(404, new JSONObject());
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        };

        var enrolled = client.ensureEnrolled(rpc, 1L);
        assertNotNull(enrolled);
        assertEquals("enroll-refreshed", enrolled.enrollmentId());
        assertTrue(paths.contains("POST " + AlphaHeadlessDeviceActionClient.ROUTE_REVOKE));
        assertTrue(paths.contains("POST " + AlphaHeadlessDeviceActionClient.ROUTE_REGISTER));
        assertTrue(registeredBodyCaps.contains("files.browser.v1"));
        assertTrue(registeredBodyCaps.contains("sms.compose.v1"));
        assertFalse("Unconfirmed notes.organize.v1 must NEVER be auto-granted on refresh",
            registeredBodyCaps.contains("notes.organize.v1"));
        assertFalse("Unconfirmed system.controls.v1 must NEVER be auto-granted on refresh",
            registeredBodyCaps.contains("system.controls.v1"));
    }

    @Test public void idleStaleEnrollmentPreservesPreviouslyGrantedOwnerControlsAndRetriesSafelyAfterRevokeFailure() throws Exception {
        var exec = new FakeDeviceActionExecutor();
        exec.installedApps.clear();
        exec.installedApps.addAll(List.of("messages", "files", "notes"));
        exec.display = true;
        exec.viewOpen = false;
        exec.telephonyReads = false;
        exec.contactWrites = false;
        exec.calendarReads = false;

        var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, ignored -> null, exec, testExecutor, () -> true);
        List<String> registered = new ArrayList<>(List.of("sms.compose.v1", "notes.organize.v1"));
        List<String> lastRegisteredCaps = new ArrayList<>();
        AtomicBoolean revoked = new AtomicBoolean(false);
        AtomicBoolean failFirstRegister = new AtomicBoolean(true);

        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            try {
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(new JSONObject()
                        .put("protocol", 1)
                        .put("agentId", TEST_AGENT_ID)
                        .put("identityId", TEST_IDENTITY_ID)
                        .put("deviceActions", new JSONObject().put("protocol", 1).put("capabilities", new JSONArray(
                            List.of("sms.compose.v1", "files.browser.v1", "notes.organize.v1", "system.controls.v1")
                        ))));
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    if (revoked.get()) return statusJson(401, new JSONObject().put("error", "device_unauthorized"));
                    JSONObject ctx = new JSONObject()
                        .put("agentId", TEST_AGENT_ID)
                        .put("installationId", TEST_AGENT_ID)
                        .put("subjectUserId", TEST_IDENTITY_ID)
                        .put("enrollmentId", TEST_ENROLLMENT_ID);
                    if ("registered-capabilities-v1".equals(headers.get("x-eliza-device-context"))) {
                        ctx.put("registeredCapabilities", new JSONArray(registered));
                    }
                    return okJson(ctx);
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    JSONArray terminalOnly = new JSONArray()
                        .put(proposalJson("old-done", TEST_DIGEST, TEST_ENROLLMENT_ID, "done", "2026-12-09T17:00:00Z", new JSONObject()))
                        .put(proposalJson("old-expired-pending", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T17:00:00Z", new JSONObject()));
                    return okJson(new JSONObject().put("proposals", terminalOnly));
                }
                if ("POST".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_REVOKE.equals(path)) {
                    revoked.set(true);
                    return okJson(new JSONObject().put("revoked", true));
                }
                if ("POST".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_REGISTER.equals(path)) {
                    if (failFirstRegister.compareAndSet(true, false)) {
                        return statusJson(503, new JSONObject().put("error", "transient"));
                    }
                    revoked.set(false);
                    lastRegisteredCaps.clear();
                    JSONObject parsed = new JSONObject(new String(body, StandardCharsets.UTF_8));
                    JSONArray bodyCaps = parsed.getJSONArray("capabilities");
                    for (int i = 0; i < bodyCaps.length(); i++) {
                        String c = bodyCaps.getString(i).trim();
                        if (!c.isEmpty()) lastRegisteredCaps.add(c);
                    }
                    String capHeader = String.valueOf(headers.get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES));
                    assertTrue(capHeader.contains("notes.organize.v1"));
                    assertFalse(capHeader.contains("system.controls.v1"));
                    return okJson(new JSONObject()
                        .put("agentId", TEST_AGENT_ID)
                        .put("installationId", TEST_AGENT_ID)
                        .put("subjectUserId", TEST_IDENTITY_ID)
                        .put("enrollmentId", "enroll-after-retry"));
                }
                return statusJson(404, new JSONObject());
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        };

        assertNull(client.ensureEnrolled(rpc, 1L));
        var recovered = client.ensureEnrolled(rpc, 1L);
        assertNotNull(recovered);
        assertEquals("enroll-after-retry", recovered.enrollmentId());
        assertTrue(lastRegisteredCaps.contains("files.browser.v1"));
        assertTrue("Previously granted notes.organize.v1 must be preserved", lastRegisteredCaps.contains("notes.organize.v1"));
        assertFalse("Unconfirmed system.controls.v1 must stay ungranted even after transient revoke->register retry",
            lastRegisteredCaps.contains("system.controls.v1"));
    }

    @Test public void busyEnrollmentWithUnsettledOrActiveProposalSkipsStaleRefresh() throws Exception {
        for (String busyState : List.of("reconciliation_required", "executing", "pending", "approved")) {
            var exec = new FakeDeviceActionExecutor();
            exec.installedApps.clear();
            exec.installedApps.addAll(List.of("messages", "files"));
            exec.viewOpen = false;
            exec.telephonyReads = false;
            exec.contactWrites = false;
            exec.calendarReads = false;

            var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, ignored -> null, exec, testExecutor, () -> true);
            AtomicBoolean revokeCalled = new AtomicBoolean(false);
            AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
                try {
                    if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                        return okJson(new JSONObject()
                            .put("protocol", 1)
                            .put("agentId", TEST_AGENT_ID)
                            .put("identityId", TEST_IDENTITY_ID)
                            .put("deviceActions", new JSONObject().put("protocol", 1).put("capabilities", new JSONArray(
                                List.of("sms.compose.v1", "files.browser.v1")
                            ))));
                    }
                    if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                        JSONObject ctx = new JSONObject()
                            .put("agentId", TEST_AGENT_ID)
                            .put("installationId", TEST_AGENT_ID)
                            .put("subjectUserId", TEST_IDENTITY_ID)
                            .put("enrollmentId", TEST_ENROLLMENT_ID);
                        if ("registered-capabilities-v1".equals(headers.get("x-eliza-device-context"))) {
                            ctx.put("registeredCapabilities", new JSONArray(List.of("sms.compose.v1")));
                        }
                        return okJson(ctx);
                    }
                    if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                        return okJson(new JSONObject().put("proposals", new JSONArray().put(
                            proposalJson("busy-row", TEST_DIGEST, TEST_ENROLLMENT_ID, busyState, "2026-12-09T19:00:00Z", new JSONObject())
                        )));
                    }
                    if ("POST".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_REVOKE.equals(path)) {
                        revokeCalled.set(true);
                        return okJson(new JSONObject().put("revoked", true));
                    }
                    return statusJson(404, new JSONObject());
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            };

            var enrolled = client.ensureEnrolled(rpc, 1L);
            assertNotNull("Busy state " + busyState + " should keep active enrollment", enrolled);
            assertEquals(TEST_ENROLLMENT_ID, enrolled.enrollmentId());
            assertFalse("Busy state " + busyState + " must never revoke enrollment", revokeCalled.get());
        }
    }

    @Test public void durableOwnerControlStoreSurvivesNewClientRestartAfterRevokeAndAbortsRevokeWhenSaveFails() throws Exception {
        for (List<String> initialRegistered : List.of(
            List.of("sms.compose.v1"),
            List.of("sms.compose.v1", "notes.organize.v1")
        )) {
            boolean expectNotes = initialRegistered.contains("notes.organize.v1");
            var exec = new FakeDeviceActionExecutor();
            exec.installedApps.clear();
            exec.installedApps.addAll(List.of("messages", "files", "notes"));
            exec.display = true;
            exec.viewOpen = false;
            exec.telephonyReads = false;
            exec.contactWrites = false;
            exec.calendarReads = false;

            var durableStore = AlphaHeadlessDeviceActionClient.inMemoryOwnerControlStore();
            var clientBeforeCrash = new AlphaHeadlessDeviceActionClient(
                slot -> TEST_KEY, ignored -> null, exec, testExecutor, () -> true, null, durableStore);
            var clientAfterRestart = new AlphaHeadlessDeviceActionClient(
                slot -> TEST_KEY, ignored -> null, exec, testExecutor, () -> true, null, durableStore);

            List<String> lastRegisteredCaps = new ArrayList<>();
            AtomicBoolean revoked = new AtomicBoolean(false);
            AtomicBoolean failFirstRegister = new AtomicBoolean(true);

            AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
                try {
                    if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                        return okJson(new JSONObject()
                            .put("protocol", 1)
                            .put("agentId", TEST_AGENT_ID)
                            .put("identityId", TEST_IDENTITY_ID)
                            .put("deviceActions", new JSONObject().put("protocol", 1).put("capabilities", new JSONArray(
                                List.of("sms.compose.v1", "files.browser.v1", "notes.organize.v1", "system.controls.v1")
                            ))));
                    }
                    if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                        if (revoked.get()) return statusJson(401, new JSONObject().put("error", "device_unauthorized"));
                        JSONObject ctx = new JSONObject()
                            .put("agentId", TEST_AGENT_ID)
                            .put("installationId", TEST_AGENT_ID)
                            .put("subjectUserId", TEST_IDENTITY_ID)
                            .put("enrollmentId", TEST_ENROLLMENT_ID);
                        if ("registered-capabilities-v1".equals(headers.get("x-eliza-device-context"))) {
                            ctx.put("registeredCapabilities", new JSONArray(initialRegistered));
                        }
                        return okJson(ctx);
                    }
                    if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                        return okJson(new JSONObject().put("proposals", new JSONArray()));
                    }
                    if ("POST".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_REVOKE.equals(path)) {
                        assertNotNull("Durable marker must be persisted BEFORE revoke", durableStore.load(TEST_AGENT_ID));
                        revoked.set(true);
                        return okJson(new JSONObject().put("revoked", true));
                    }
                    if ("POST".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_REGISTER.equals(path)) {
                        if (failFirstRegister.compareAndSet(true, false)) {
                            return statusJson(503, new JSONObject().put("error", "transient"));
                        }
                        revoked.set(false);
                        lastRegisteredCaps.clear();
                        JSONArray bodyCaps = new JSONObject(new String(body, StandardCharsets.UTF_8)).getJSONArray("capabilities");
                        for (int i = 0; i < bodyCaps.length(); i++) lastRegisteredCaps.add(bodyCaps.getString(i));
                        return okJson(new JSONObject()
                            .put("agentId", TEST_AGENT_ID)
                            .put("installationId", TEST_AGENT_ID)
                            .put("subjectUserId", TEST_IDENTITY_ID)
                            .put("enrollmentId", "enroll-after-restart"));
                    }
                    return statusJson(404, new JSONObject());
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            };

            assertNull(clientBeforeCrash.ensureEnrolled(rpc, 1L));
            assertNotNull("Marker must remain persisted after failed register", durableStore.load(TEST_AGENT_ID));

            // Simulate Core restart: completely fresh AlphaHeadlessDeviceActionClient instance
            var recovered = clientAfterRestart.ensureEnrolled(rpc, 2L);
            assertNotNull(recovered);
            assertEquals("enroll-after-restart", recovered.enrollmentId());
            assertNull("Marker must be cleared after confirmed register", durableStore.load(TEST_AGENT_ID));
            assertTrue(lastRegisteredCaps.contains("files.browser.v1"));
            assertEquals(expectNotes, lastRegisteredCaps.contains("notes.organize.v1"));
            assertFalse("Unconfirmed system.controls.v1 must NEVER be auto-granted after crash/restart",
                lastRegisteredCaps.contains("system.controls.v1"));
        }

        // Failing durable save must refuse to call POST /revoke
        var failingStore = new AlphaHeadlessDeviceActionClient.PreservedOwnerControlStore() {
            @Override public Set<String> load(String agentId) { return null; }
            @Override public boolean save(String agentId, Set<String> preserved) { return false; }
            @Override public void clear(String agentId) {}
        };
        var exec = new FakeDeviceActionExecutor();
        exec.installedApps.clear();
        exec.installedApps.addAll(List.of("messages", "files"));
        exec.viewOpen = false;
        exec.telephonyReads = false;
        exec.contactWrites = false;
        exec.calendarReads = false;
        var guardedClient = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY, ignored -> null, exec, testExecutor, () -> true, null, failingStore);
        AtomicBoolean revokeCalled = new AtomicBoolean(false);
        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            try {
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(new JSONObject()
                        .put("protocol", 1)
                        .put("agentId", TEST_AGENT_ID)
                        .put("identityId", TEST_IDENTITY_ID)
                        .put("deviceActions", new JSONObject().put("protocol", 1).put("capabilities", new JSONArray(
                            List.of("sms.compose.v1", "files.browser.v1")
                        ))));
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return okJson(new JSONObject()
                        .put("agentId", TEST_AGENT_ID)
                        .put("installationId", TEST_AGENT_ID)
                        .put("subjectUserId", TEST_IDENTITY_ID)
                        .put("enrollmentId", TEST_ENROLLMENT_ID)
                        .put("registeredCapabilities", new JSONArray(List.of("sms.compose.v1"))));
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    return okJson(new JSONObject().put("proposals", new JSONArray()));
                }
                if ("POST".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_REVOKE.equals(path)) {
                    revokeCalled.set(true);
                    return okJson(new JSONObject().put("revoked", true));
                }
                return statusJson(404, new JSONObject());
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        };
        var kept = guardedClient.ensureEnrolled(rpc, 1L);
        assertNotNull(kept);
        assertEquals(TEST_ENROLLMENT_ID, kept.enrollmentId());
        assertFalse("Must never revoke enrollment if durable owner-control save fails", revokeCalled.get());
    }

    @Test
    public void calendarEditReceiptTimeoutCoversColdOpenSyncAndOverlayCollapseFollowsCalendarFlow() throws Exception {
        assertTrue(AlphaHeadlessDeviceActionClient.CALENDAR_EDIT_RECEIPT_TIMEOUT_MS >= 15_000L);
        assertTrue(AlphaHeadlessDeviceActionClient.CALENDAR_EDIT_RECEIPT_TIMEOUT_MS < 30_000L);

        var event = new JSONObject()
            .put("title", "test event")
            .put("allDay", false)
            .put("start", "2026-12-15T17:00:00.000Z")
            .put("end", "2026-12-15T18:00:00.000Z");
        var opened = new ActionOpenReceipt(
            true,
            new JSONObject()
                .put("version", 1)
                .put("kind", "calendar_edit_local")
                .put("status", "opened")
                .put("timeZone", "UTC")
                .put("events", new JSONArray().put(event))
                .put("shown", event)
                .toString(),
            null
        );
        var noMatch = new ActionOpenReceipt(
            true,
            new JSONObject()
                .put("version", 1)
                .put("kind", "calendar_edit_local")
                .put("status", "no-match")
                .put("timeZone", "UTC")
                .put("events", new JSONArray())
                .toString(),
            null
        );
        var failed = new ActionOpenReceipt(false, null, "RouteRefused");
        assertTrue(AlphaHeadlessDeviceActionClient.shouldForceCollapseAfterCalendarEdit(opened));
        assertFalse(AlphaHeadlessDeviceActionClient.shouldForceCollapseAfterCalendarEdit(noMatch));
        assertFalse(AlphaHeadlessDeviceActionClient.shouldForceCollapseAfterCalendarEdit(failed));
        assertFalse(AlphaHeadlessDeviceActionClient.shouldForceCollapseAfterCalendarEdit(null));

        var policy = ai.alphacompute.ipc.AlphaSuitePolicy.defaults();
        var normalCollapse = new java.util.concurrent.atomic.AtomicInteger(0);
        var forcedCollapse = new java.util.concurrent.atomic.AtomicInteger(0);
        ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.LaunchExecutor launcher =
            new ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.LaunchExecutor() {
            @Override public boolean isSignedAlphaInstalled(String packageName) {
                return "ai.alphacompute.native.calendar".equals(packageName);
            }
            @Override public boolean launchSettingsRoute(String packageName, String route) { return false; }
            @Override public boolean launchAgentOpen(
                String packageName,
                String rawUri,
                String claimId,
                String payloadJson,
                java.util.function.Consumer<Boolean> onResult
            ) {
                return false;
            }
            @Override public boolean launchAgentOpenWithReceipt(
                String packageName,
                String deepUri,
                String nonce,
                String payloadJson,
                java.util.function.Consumer<ActionOpenReceipt> callback
            ) {
                callback.accept(new ActionOpenReceipt(true, "{}", null));
                return true;
            }
            @Override public boolean launchPackage(String packageName) { return false; }
            @Override public boolean launchHome() { return false; }
            @Override public void collapseOverlay() { normalCollapse.incrementAndGet(); }
            @Override public void collapseOverlayForBrowserPage() { forcedCollapse.incrementAndGet(); }
        };

        var forced = AlphaHeadlessDeviceActionClient.launchSignedAlphaUriWithReceipt(
            policy,
            "ai.alphacompute.native.calendar",
            ai.alphacompute.ipc.AlphaCalendarAvailability.URI,
            "{}",
            5_000L,
            null,
            true,
            launcher
        );
        assertNotNull(forced);
        assertTrue(forced.switched());
        assertEquals(1, forcedCollapse.get());
        assertEquals(0, normalCollapse.get());

        var soft = AlphaHeadlessDeviceActionClient.launchSignedAlphaUriWithReceipt(
            policy,
            "ai.alphacompute.native.calendar",
            ai.alphacompute.ipc.AlphaCalendarEdit.URI,
            "{}",
            5_000L,
            null,
            false,
            launcher
        );
        assertNotNull(soft);
        assertTrue(soft.switched());
        assertEquals(1, forcedCollapse.get());
        assertEquals(1, normalCollapse.get());
    }

    @Test
    public void cameraCapturePhotoForcesHalfSheetCollapseAndCarriesExactLensAndReceipt() throws Exception {
        var policy = ai.alphacompute.ipc.AlphaSuitePolicy.defaults();
        var normalCollapse = new java.util.concurrent.atomic.AtomicInteger(0);
        var forcedCollapse = new java.util.concurrent.atomic.AtomicInteger(0);
        var launchedPkg = new java.util.concurrent.atomic.AtomicReference<String>();
        var launchedUri = new java.util.concurrent.atomic.AtomicReference<String>();
        var launchedPayload = new java.util.concurrent.atomic.AtomicReference<String>();
        var ownerAlive = new AtomicBoolean(true);
        var retireMidFlight = new AtomicBoolean(false);
        String receiptJson = new JSONObject()
            .put("view", "camera")
            .put("action", "capture")
            .put("mediaId", "42")
            .put("width", 1920)
            .put("height", 1080)
            .put("mime", "image/jpeg")
            .toString();

        ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.LaunchExecutor launcher =
            new ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.LaunchExecutor() {
            @Override public boolean isSignedAlphaInstalled(String packageName) {
                return "ai.alphacompute.native.camera".equals(packageName);
            }
            @Override public boolean launchSettingsRoute(String packageName, String route) { return false; }
            @Override public boolean launchAgentOpen(
                String packageName,
                String rawUri,
                String claimId,
                String payloadJson,
                java.util.function.Consumer<Boolean> onResult
            ) {
                return false;
            }
            @Override public boolean launchAgentOpenWithReceipt(
                String packageName,
                String deepUri,
                String nonce,
                String payloadJson,
                java.util.function.Consumer<ActionOpenReceipt> callback
            ) {
                launchedPkg.set(packageName);
                launchedUri.set(deepUri);
                launchedPayload.set(payloadJson);
                if (retireMidFlight.get()) ownerAlive.set(false);
                callback.accept(new ActionOpenReceipt(true, receiptJson, null));
                return true;
            }
            @Override public boolean launchPackage(String packageName) { return false; }
            @Override public boolean launchHome() { return false; }
            @Override public void collapseOverlay() { normalCollapse.incrementAndGet(); }
            @Override public void collapseOverlayForBrowserPage() { forcedCollapse.incrementAndGet(); }
        };

        var backReceipt = AlphaHeadlessDeviceActionClient.launchCameraCapturePhoto(
            policy,
            null,
            ownerAlive::get,
            launcher
        );
        assertNotNull(backReceipt);
        assertTrue(backReceipt.switched());
        assertEquals(receiptJson, backReceipt.resultJson());
        assertEquals("ai.alphacompute.native.camera", launchedPkg.get());
        assertEquals("alpha://camera/capture", launchedUri.get());
        JSONObject backPayload = new JSONObject(launchedPayload.get());
        assertEquals("Camera", backPayload.getString("view"));
        assertEquals("capture", backPayload.getString("action"));
        assertFalse(backPayload.has("lens"));
        assertEquals("Camera capture must force-collapse half-sheet so CameraActivity gains window focus", 1, forcedCollapse.get());
        assertEquals("Camera capture must not use soft full-only collapse", 0, normalCollapse.get());

        var frontReceipt = AlphaHeadlessDeviceActionClient.launchCameraCapturePhoto(
            policy,
            "front",
            ownerAlive::get,
            launcher
        );
        assertNotNull(frontReceipt);
        assertTrue(frontReceipt.switched());
        assertEquals("alpha://camera/capture?lens=front", launchedUri.get());
        JSONObject frontPayload = new JSONObject(launchedPayload.get());
        assertEquals("front", frontPayload.getString("lens"));
        assertEquals(2, forcedCollapse.get());
        assertEquals(0, normalCollapse.get());

        // Mid-flight owner retirement returns Stale rather than confirming capture.
        retireMidFlight.set(true);
        var stale = AlphaHeadlessDeviceActionClient.launchCameraCapturePhoto(
            policy,
            "back",
            ownerAlive::get,
            launcher
        );
        assertNotNull(stale);
        assertFalse(stale.switched());
        assertEquals("Stale", stale.errorCode());
        assertEquals(3, forcedCollapse.get());

        // Already-retired owner refuses before launching or collapsing.
        retireMidFlight.set(false);
        assertNull(AlphaHeadlessDeviceActionClient.launchCameraCapturePhoto(
            policy,
            null,
            ownerAlive::get,
            launcher
        ));
        assertEquals(3, forcedCollapse.get());
        assertEquals(0, normalCollapse.get());
    }

    @Test
    public void contactNotDispatchedOutcomesSettleNothingRanWhileWriteFailuresRemainUncertain() throws Exception {
        FakeDeviceActionExecutor exec = new FakeDeviceActionExecutor();
        exec.allowContactCreate = false;
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            exec,
            testExecutor
        );

        // contact_show NOT_FOUND and UNAVAILABLE settle via DEVICE_NOT_DISPATCHED (never ReportedUnknown).
        for (var st : List.of(
            AlphaHeadlessDeviceActionClient.ContactShowStatus.NOT_FOUND,
            AlphaHeadlessDeviceActionClient.ContactShowStatus.UNAVAILABLE
        )) {
            exec.contactShowStatus = st;
            List<RecordedRpc> calls = new ArrayList<>();
            JSONObject prop = proposalJson(
                "prop-c-show-" + st.name().toLowerCase(java.util.Locale.ROOT),
                TEST_DIGEST,
                TEST_ENROLLMENT_ID,
                "pending",
                "2026-12-09T19:00:00Z",
                new JSONObject().put("type", "contact_show").put("query", "Test User")
            );
            var expectedOutcome = st == AlphaHeadlessDeviceActionClient.ContactShowStatus.NOT_FOUND
                ? AlphaHeadlessDeviceActionClient.ExecutionOutcome.NOT_FOUND
                : AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE;
            assertEquals(
                expectedOutcome,
                client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(calls, prop), 1L, (t, d, a, c, ch) -> ch.accept(true))
                    .get(0).get(5, TimeUnit.SECONDS)
            );
            JSONObject receipt = lastReceipt(calls);
            assertEquals("failed", receipt.getString("outcome"));
            assertEquals("DEVICE_NOT_DISPATCHED", receipt.getString("code"));
            assertFalse("not-dispatched receipt must omit result per spec/agent/deviceActions/operations.md", receipt.has("result"));
        }

        // contact_create launch refusal settles via DEVICE_NOT_DISPATCHED.
        List<RecordedRpc> createCalls = new ArrayList<>();
        JSONObject createProp = proposalJson(
            "prop-c-create-unavail",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "contact_create")
                .put("contact", new JSONObject().put("displayName", "Test User").put("phoneNumbers", new JSONArray().put("5550100")))
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(createCalls, createProp), 1L, (t, d, a, c, ch) -> ch.accept(true))
                .get(0).get(5, TimeUnit.SECONDS)
        );
        JSONObject createReceipt = lastReceipt(createCalls);
        assertEquals("failed", createReceipt.getString("outcome"));
        assertEquals("DEVICE_NOT_DISPATCHED", createReceipt.getString("code"));
        assertFalse(createReceipt.has("result"));

        // contact_update NOT_FOUND, UNCHANGED, UNAVAILABLE settle via DEVICE_NOT_DISPATCHED.
        for (var st : List.of(
            AlphaHeadlessDeviceActionClient.ContactWriteStatus.NOT_FOUND,
            AlphaHeadlessDeviceActionClient.ContactWriteStatus.UNCHANGED,
            AlphaHeadlessDeviceActionClient.ContactWriteStatus.UNAVAILABLE
        )) {
            exec.contactUpdateStatus = st;
            List<RecordedRpc> calls = new ArrayList<>();
            JSONObject prop = proposalJson(
                "prop-c-upd-" + st.name().toLowerCase(java.util.Locale.ROOT),
                TEST_DIGEST,
                TEST_ENROLLMENT_ID,
                "pending",
                "2026-12-09T19:00:00Z",
                new JSONObject().put("type", "contact_update")
                    .put("query", "Test User")
                    .put("set", new JSONObject().put("phoneNumbers", new JSONArray().put("5550199")))
            );
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(calls, prop), 1L, (t, d, a, c, ch) -> ch.accept(true))
                .get(0).get(5, TimeUnit.SECONDS);
            JSONObject receipt = lastReceipt(calls);
            assertEquals("failed", receipt.getString("outcome"));
            assertEquals("DEVICE_NOT_DISPATCHED", receipt.getString("code"));
            assertFalse(receipt.has("result"));
        }

        // contact_update FAILED (e.g. applyBatch threw) MUST stay uncertain (no DEVICE_NOT_DISPATCHED).
        exec.contactUpdateStatus = AlphaHeadlessDeviceActionClient.ContactWriteStatus.FAILED;
        List<RecordedRpc> updateFailedCalls = new ArrayList<>();
        JSONObject updateFailedProp = proposalJson(
            "prop-c-upd-failed",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "contact_update")
                .put("query", "Test User")
                .put("set", new JSONObject().put("phoneNumbers", new JSONArray().put("5550199")))
        );
        assertEquals(
            AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE,
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(updateFailedCalls, updateFailedProp), 1L, (t, d, a, c, ch) -> ch.accept(true))
                .get(0).get(5, TimeUnit.SECONDS)
        );
        JSONObject updateFailedReceipt = lastReceipt(updateFailedCalls);
        assertEquals("failed", updateFailedReceipt.getString("outcome"));
        assertFalse(updateFailedReceipt.has("code"));
        assertEquals("contact-write", updateFailedReceipt.getJSONObject("result").getString("kind"));
        assertEquals("failed", updateFailedReceipt.getJSONObject("result").getString("status"));

        // contact_delete NOT_FOUND and UNAVAILABLE settle via DEVICE_NOT_DISPATCHED; FAILED stays uncertain.
        for (var st : List.of(
            AlphaHeadlessDeviceActionClient.ContactWriteStatus.NOT_FOUND,
            AlphaHeadlessDeviceActionClient.ContactWriteStatus.UNAVAILABLE
        )) {
            exec.contactDeleteStatus = st;
            List<RecordedRpc> calls = new ArrayList<>();
            JSONObject prop = proposalJson(
                "prop-c-del-" + st.name().toLowerCase(java.util.Locale.ROOT),
                TEST_DIGEST,
                TEST_ENROLLMENT_ID,
                "pending",
                "2026-12-09T19:00:00Z",
                new JSONObject().put("type", "contact_delete").put("query", "Test User")
            );
            client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(calls, prop), 1L, (t, d, a, c, ch) -> ch.accept(true))
                .get(0).get(5, TimeUnit.SECONDS);
            JSONObject receipt = lastReceipt(calls);
            assertEquals("failed", receipt.getString("outcome"));
            assertEquals("DEVICE_NOT_DISPATCHED", receipt.getString("code"));
            assertFalse(receipt.has("result"));
        }

        exec.contactDeleteStatus = AlphaHeadlessDeviceActionClient.ContactWriteStatus.FAILED;
        List<RecordedRpc> deleteFailedCalls = new ArrayList<>();
        JSONObject deleteFailedProp = proposalJson(
            "prop-c-del-failed",
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            "2026-12-09T19:00:00Z",
            new JSONObject().put("type", "contact_delete").put("query", "Test User")
        );
        client.pollAndReviewPendingProposals(fullCapabilitiesApproveRpc(deleteFailedCalls, deleteFailedProp), 1L, (t, d, a, c, ch) -> ch.accept(true))
            .get(0).get(5, TimeUnit.SECONDS);
        JSONObject deleteFailedReceipt = lastReceipt(deleteFailedCalls);
        assertEquals("failed", deleteFailedReceipt.getString("outcome"));
        assertFalse(deleteFailedReceipt.has("code"));
        assertEquals("contact-write", deleteFailedReceipt.getJSONObject("result").getString("kind"));
        assertEquals("failed", deleteFailedReceipt.getJSONObject("result").getString("status"));
    }

    @Test
    public void idleRefreshProposalProbeOmitsOlderReminderVersionSoBusyProposalsAreNeverMasked() throws Exception {
        var exec = new FakeDeviceActionExecutor();
        exec.installedApps.clear();
        exec.installedApps.addAll(List.of("messages", "files", "notes"));
        exec.display = true;
        exec.viewOpen = false;
        exec.telephonyReads = false;
        exec.contactWrites = false;
        exec.calendarReads = false;

        var client = new AlphaHeadlessDeviceActionClient(slot -> TEST_KEY, ignored -> null, exec, testExecutor, () -> true);
        AtomicBoolean revokeCalled = new AtomicBoolean(false);
        AtomicReference<String> probeCapsHeader = new AtomicReference<>("");
        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            try {
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(new JSONObject()
                        .put("protocol", 1)
                        .put("agentId", TEST_AGENT_ID)
                        .put("identityId", TEST_IDENTITY_ID)
                        .put("deviceActions", new JSONObject().put("protocol", 1).put("capabilities", new JSONArray(
                            List.of(
                                "sms.compose.v1",
                                "files.browser.v1",
                                "reminders.local-record.v1",
                                "reminders.local-record.v2"
                            )
                        ))));
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    JSONObject ctx = new JSONObject()
                        .put("agentId", TEST_AGENT_ID)
                        .put("installationId", TEST_AGENT_ID)
                        .put("subjectUserId", TEST_IDENTITY_ID)
                        .put("enrollmentId", TEST_ENROLLMENT_ID);
                    if ("registered-capabilities-v1".equals(headers.get("x-eliza-device-context"))) {
                        ctx.put("registeredCapabilities", new JSONArray(List.of("sms.compose.v1")));
                    }
                    return okJson(ctx);
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    String capHeader = String.valueOf(headers.get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES));
                    probeCapsHeader.set(capHeader);
                    List<String> caps = List.of(capHeader.split(","));
                    if (caps.contains("reminders.local-record.v1") && caps.contains("reminders.local-record.v2")) {
                        return okJson(new JSONObject().put("proposals", new JSONArray()));
                    }
                    return okJson(new JSONObject().put("proposals", new JSONArray().put(
                        proposalJson("busy-recon", TEST_DIGEST, TEST_ENROLLMENT_ID, "reconciliation_required", "2026-12-09T19:00:00Z", new JSONObject())
                    )));
                }
                if ("POST".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_REVOKE.equals(path)) {
                    revokeCalled.set(true);
                    return okJson(new JSONObject().put("revoked", true));
                }
                return statusJson(404, new JSONObject());
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        };

        var enrolled = client.ensureEnrolled(rpc, 1L);
        assertNotNull(enrolled);
        assertEquals(TEST_ENROLLMENT_ID, enrolled.enrollmentId());
        assertFalse("Busy proposal must NEVER be masked by sending both reminder record versions", revokeCalled.get());
        List<String> sent = List.of(probeCapsHeader.get().split(","));
        assertTrue(sent.contains("reminders.local-record.v2"));
        assertFalse(sent.contains("reminders.local-record.v1"));
    }

    private static CompletableFuture<AgentChannel.Response> okJson(JSONObject obj) {
        return statusJson(200, obj);
    }

    private static CompletableFuture<AgentChannel.Response> statusJson(int status, JSONObject obj) {
        return CompletableFuture.completedFuture(
            new AgentChannel.Response(status, obj.toString().getBytes(StandardCharsets.UTF_8))
        );
    }
}

package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.headless.AlphaHeadlessLocationProvider;
import ai.alphacompute.alphaphone.ipc.AlphaAgentBrokerService;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.alphaphone.ipc.AlphaSuitePolicyLoader;
import ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayController;
import ai.alphacompute.alphaphone.overlay.AlphaOverlayChatClient;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaControlBridgeClient;
import ai.alphacompute.control.AlphaControlPolicy;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.IAlphaActionCallback;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.ChannelPolicy.Outcome;
import ai.eliza.os.agent.ChannelPolicy.Topic;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.UserManager;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Headless Core view and app-open handler bridging Resident Agent {@code VIEWS}, {@code BROWSER_OPEN},
 * and Maps handoffs to installed pure-native Alpha APKs without requiring a mounted WebView shell.
 */
public final class AlphaHeadlessViewOpenHandler {
    private static final String TAG = "AlphaHeadlessViewOpen";
    private static final String VIEW_DELIVERY_COMPLETED_ACTION = "completed-action";
    private static final String NOTES_EDITOR_PROTOCOL = "saved-note-v1";
    private static final String TELEGRAM_SAVED_SUBVIEW = "telegram-saved-messages-v1";
    private static final String VIEW_TYPE_MAPS_HANDOFF = "maps-handoff";
    private static final String VIEW_TYPE_BROWSER_COMMAND = "browser-command";
    private static final String MAPS_HANDOFF_SUBVIEW_PREFIX = "maps-handoff:";
    private static final String PLACE_NEAR = "place-near";
    private static final String VIEW_FEED_OWNER = "alpha-headless-view-feed";
    private static final String CAPABILITY_BROWSER_COMMAND = "browser-command";
    static final String NOTES_FOLDERS_AUTHORITY = "ai.alphacompute.native.notes.folders";
    static final String NOTES_FOLDERS_METHOD = "list_folders";
    static final String NOTES_FOLDERS_KEY = "folders";
    private static final String NATIVE_NOTES_PACKAGE = "ai.alphacompute.native.notes";
    private static final int MAX_NOTES_FOLDERS = 100;
    private static final int MAX_NOTES_FOLDER_NAME_LENGTH = 40;
    private static final Pattern NOTES_FOLDER_ID_PATTERN =
        Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$");
    private static final Pattern APP_REQUEST = Pattern.compile(
        "(?i:(?:please[, ]+)?(?:open(?: up)?|show|launch|bring up|go to|switch to) (?:my |the )?([a-z]{1,80})(?: app)?(?:,? please)?[.!]?)"
    );
    private static final Pattern NOTES_FOLDER_UTTERANCE = Pattern.compile(
        "\\b(?:notes?|folders?|notebooks?|save|write\\s+(?:that|this|it)\\s+down)\\b",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );
    private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");
    public static final String OS_SETTINGS_PACKAGE = "ai.alphacompute.os.settings";
    public static final String OS_SETTINGS_OPEN_ACTION = "ai.alphacompute.os.settings.OPEN";
    public static final String OS_SETTINGS_EXTRA_ROUTE = "ai.alphacompute.os.settings.EXTRA_ROUTE";
    private static final String ROUTE_INTERACT_CLAIM = "/api/views/interact-claim";
    private static final String ROUTE_INTERACT_RESULT = "/api/views/interact-result";
    private static final int MAX_UI_VIEWS = 64;
    private static final int MAX_RECENT_REQUEST_IDS = 128;
    private static final int MAX_VIEW_FEED_SUBSCRIPTIONS = 8;
    private static final int MAX_SSE_LINE_BYTES = 256 * 1024;
    private static final long AGENT_RPC_TIMEOUT_MS = 10_000L;
    private static final long ACTION_CALLBACK_TIMEOUT_MS = 1_500L;
    private static final long MAPS_ACTION_CALLBACK_TIMEOUT_MS = 8_000L;
    private static final long SAVED_NOTE_CALLBACK_TIMEOUT_MS = 3_000L;
    /** Files answers once the place it opened is listed, within 4 seconds. */
    private static final long FILES_CALLBACK_TIMEOUT_MS = 5_000L;
    private static final long TELEGRAM_SAVED_CALLBACK_TIMEOUT_MS = 4_000L;
    private static final long HANDOFF_DEDUP_WINDOW_MS = 3_000L;
    private static final long BACK_TRANSITION_TIMEOUT_MS = 1_000L;

    private static final Pattern CLIENT_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
    private static final Pattern VIEW_ID_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]{0,63}$");
    private static final Pattern OBSERVATION_VIEW_PATTERN = Pattern.compile("^[a-z][a-z0-9-]{0,63}$");
    static final String OBSERVATION_VIEW_HOME = "home";
    static final String OBSERVATION_VIEW_EXTERNAL = "external";
    private static final Set<String> KNOWN_LAUNCHER_PACKAGES = Set.of(
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher",
        "com.sec.android.app.launcher",
        "com.miui.home",
        "com.oneplus.launcher",
        "com.oppo.launcher",
        "com.huawei.android.launcher",
        "com.teslacoilsw.launcher",
        "ch.deletescape.lawnchair",
        "app.lawnchair",
        "bitpit.launcher",
        "com.nothing.launcher",
        "com.asus.launcher",
        "com.sonymobile.home",
        "com.motorola.launcher3"
    );
    private static final Set<String> OVERLAY_OR_SYSTEM_UI_PACKAGES = Set.of(
        "ai.alphacompute.alphaphone",
        "ai.alphacompute.os.overlay",
        "com.android.systemui"
    );
    private static final Map<String, String> PACKAGE_TO_OBSERVATION_VIEW = buildPackageToObservationView();
    private static final Pattern ZONE_NAME_PATTERN =
        Pattern.compile("^[A-Za-z][A-Za-z0-9_+-]*(?:/[A-Za-z0-9_+-]+){0,3}$");
    private static final Pattern LOCAL_DAY_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern CONVERSATION_MESSAGES_PATH =
        Pattern.compile("^/api/conversations/[^/?#]+/messages(?:/stream)?$");
    private static final Pattern TELEGRAM_SAVED_PROMPT_PREFIX = Pattern.compile(
        "^(?:(?:hey|ok|okay)\\s+)?(?:alpha[,:]?\\s+)?(?:(?:please|can you|could you|would you|will you)\\s+)*",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );
    private static final Pattern TELEGRAM_SAVED_OPEN_PROMPT = Pattern.compile(
        "^(?:(?:open|show|go to|take me to|view|launch|pull up|bring up)\\s+(?:(?:my|the)\\s+)?"
            + "(?:telegram(?:['\\u2019]s)?\\s+saved\\s+messages(?:\\s+chat)?|saved\\s+messages(?:\\s+chat)?\\s+(?:in|on|from)\\s+telegram|saved\\s+messages(?:\\s+chat)?)"
            + "|(?:open|show|launch)\\s+telegram\\s+(?:and\\s+|to\\s+)?(?:open|show|go to|view)\\s+(?:(?:my|the)\\s+)?saved\\s+messages(?:\\s+chat)?)$",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    /** Canonical route mapping for an Alpha logical view or subview. */
    public record ViewTarget(
        String canonicalViewId,
        String appKey,
        String agentOpenPath,
        String settingsRoute,
        boolean home,
        String systemSettingsAction,
        String fallbackSystemSettingsAction
    ) {
        public ViewTarget(
            String canonicalViewId,
            String appKey,
            String agentOpenPath,
            String settingsRoute,
            boolean home
        ) {
            this(canonicalViewId, appKey, agentOpenPath, settingsRoute, home, null, null);
        }

        public String buildAlphaUri() {
            if (home || appKey == null || appKey.isEmpty()) return "";
            String path = agentOpenPath == null || agentOpenPath.isEmpty() ? "/" : agentOpenPath;
            return AlphaIpcContract.SCHEME_ALPHA + "://" + appKey + path;
        }
    }

    /** Prepared Resident Agent {@code VIEWS} navigation binding extracted from {@code actionResults}. */
    public record PreparedView(
        String requestId,
        String clientId,
        String viewId,
        String viewType,
        String installationId,
        String subview
    ) {
        public boolean isSavedNote() {
            return NOTES_EDITOR_PROTOCOL.equals(subview);
        }

        public boolean isTelegramSavedMessages() {
            return ("telegram".equals(viewId) || "telegram-saved-messages".equals(viewId))
                && TELEGRAM_SAVED_SUBVIEW.equals(subview);
        }

        public boolean isMapsHandoff() {
            return VIEW_TYPE_MAPS_HANDOFF.equals(viewType);
        }

        public boolean isBrowserCommand() {
            return VIEW_TYPE_BROWSER_COMMAND.equals(viewType);
        }
    }

    /** Prepared Resident Agent {@code BROWSER_OPEN} navigation binding extracted from {@code actionResults}. */
    public record PreparedBrowserOpen(
        String url,
        boolean atOnce,
        String clientId,
        String requestKey
    ) {}

    /** Prepared Maps search, selection or navigation handoff. */
    public record PreparedMapsHandoff(
        String action,
        boolean startNavigation,
        String name,
        String address,
        String providerPlaceId,
        Double latitude,
        Double longitude,
        String travelMode,
        boolean nearPhone,
        String requestKey,
        String provider
    ) {
        public PreparedMapsHandoff(
            String action,
            boolean startNavigation,
            String name,
            String address,
            String providerPlaceId,
            Double latitude,
            Double longitude,
            String travelMode,
            boolean nearPhone,
            String requestKey
        ) {
            this(action, startNavigation, name, address, providerPlaceId, latitude, longitude, travelMode, nearPhone, requestKey, null);
        }

        public String buildAlphaUri() {
            boolean isSearch = "MAPS_PLACE".equals(action);
            String segment = startNavigation ? "navigate" : (isSearch ? "search" : "place");
            List<String> params = new ArrayList<>();
            boolean hasCoords = latitude != null && longitude != null
                && Double.isFinite(latitude) && Double.isFinite(longitude)
                && latitude >= -90.0 && latitude <= 90.0
                && longitude >= -180.0 && longitude <= 180.0;
            if (hasCoords && !isSearch) {
                params.add("lat=" + latitude);
                params.add("lng=" + longitude);
                if (name != null && !name.isBlank()) {
                    params.add("name=" + encodeQueryValue(name));
                }
                if (address != null && !address.isBlank()) {
                    params.add("address=" + encodeQueryValue(address));
                }
                if (providerPlaceId != null && !providerPlaceId.isBlank()) {
                    params.add("providerPlaceId=" + encodeQueryValue(providerPlaceId));
                    if (provider != null && !provider.isBlank()) {
                        params.add("provider=" + encodeQueryValue(provider.trim()));
                    }
                }
            } else {
                String query = name != null && !name.isBlank()
                    ? name.trim()
                    : (address != null ? address.trim() : "");
                if (query.isEmpty()) return "";
                params.add("q=" + encodeQueryValue(query));
                if (isSearch && hasCoords) {
                    params.add("lat=" + latitude);
                    params.add("lng=" + longitude);
                }
            }
            if (startNavigation && travelMode != null && !travelMode.isBlank()) {
                params.add("mode=" + encodeQueryValue(travelMode.trim()));
            }
            if (params.isEmpty()) return "";
            return AlphaIpcContract.SCHEME_ALPHA + "://maps/" + segment + "?" + String.join("&", params);
        }

        public String toPayloadJson() {
            try {
                boolean isSearch = "MAPS_PLACE".equals(action);
                JSONObject obj = new JSONObject()
                    .put("view", "Maps")
                    .put("action", startNavigation ? "navigate" : (isSearch ? "search" : "place"));
                if (isSearch && name != null && !name.isBlank()) obj.put("query", name.trim());
                if (isSearch && nearPhone) obj.put("intent", PLACE_NEAR);
                if (name != null && !name.isBlank()) obj.put("name", name.trim());
                if (address != null && !address.isBlank()) obj.put("address", address.trim());
                if (!isSearch && providerPlaceId != null && !providerPlaceId.isBlank()) {
                    obj.put("providerPlaceId", providerPlaceId.trim());
                    if (provider != null && !provider.isBlank()) {
                        obj.put("provider", provider.trim());
                    }
                }
                if (latitude != null && longitude != null) {
                    obj.put("lat", latitude);
                    obj.put("lng", longitude);
                }
                if (startNavigation && travelMode != null && !travelMode.isBlank()) {
                    obj.put("mode", travelMode.trim());
                }
                return obj.toString();
            } catch (JSONException ignored) {
                return "";
            }
        }

        String serialize() {
            try {
                JSONObject obj = new JSONObject()
                    .put("action", action == null ? "" : action)
                    .put("startNavigation", startNavigation)
                    .put("requestKey", requestKey == null ? "" : requestKey);
                if (nearPhone) obj.put("intent", PLACE_NEAR);
                if (name != null && !name.isBlank()) obj.put("name", name);
                if (address != null && !address.isBlank()) obj.put("address", address);
                if (providerPlaceId != null && !providerPlaceId.isBlank()) {
                    obj.put("providerPlaceId", providerPlaceId);
                    if (provider != null && !provider.isBlank()) obj.put("provider", provider.trim());
                }
                if (latitude != null && longitude != null) {
                    obj.put("latitude", latitude);
                    obj.put("longitude", longitude);
                }
                if (travelMode != null && !travelMode.isBlank()) obj.put("travelMode", travelMode);
                return obj.toString();
            } catch (JSONException ignored) {
                return "";
            }
        }

        static PreparedMapsHandoff deserialize(String raw) {
            if (raw == null || raw.isBlank()) return null;
            try {
                JSONObject obj = new JSONObject(raw);
                String action = obj.optString("action", "").trim();
                boolean startNav = obj.optBoolean("startNavigation", false);
                String name = blankToNull(obj.optString("name", ""));
                String address = blankToNull(obj.optString("address", ""));
                String providerPlaceId = blankToNull(obj.optString("providerPlaceId", ""));
                String provider = blankToNull(obj.optString("provider", obj.optString("providerId", "")));
                Double lat = obj.has("latitude") ? obj.optDouble("latitude", Double.NaN) : null;
                Double lng = obj.has("longitude") ? obj.optDouble("longitude", Double.NaN) : null;
                if (lat != null && !Double.isFinite(lat)) lat = null;
                if (lng != null && !Double.isFinite(lng)) lng = null;
                String travelMode = blankToNull(obj.optString("travelMode", ""));
                boolean nearPhone = PLACE_NEAR.equals(obj.opt("intent"));
                if (obj.has("intent") && (!nearPhone || !"MAPS_PLACE".equals(action) || startNav
                    || obj.has("latitude") || obj.has("longitude"))) return null;
                String requestKey = obj.optString("requestKey", "").trim();
                PreparedMapsHandoff parsed = new PreparedMapsHandoff(
                    action,
                    startNav,
                    name,
                    address,
                    providerPlaceId,
                    lat,
                    lng,
                    travelMode,
                    nearPhone,
                    requestKey,
                    providerPlaceId != null ? provider : null
                );
                return parsed.buildAlphaUri().isEmpty() ? null : parsed;
            } catch (JSONException invalid) {
                return null;
            }
        }
    }

    /** Prepared Resident Agent {@code BROWSER_BACK}, {@code BROWSER_FORWARD}, or {@code BROWSER_RELOAD} command. */
    public record PreparedBrowserCommand(
        String requestId,
        String clientId,
        String installationId,
        String subaction,
        boolean interactFrame,
        String requestKey
    ) {}

    /** Review callback surfaced when {@code BROWSER_OPEN} requests owner approval ({@code atOnce == false}). */
    @FunctionalInterface
    public interface BrowserOpenReviewer {
        void review(String title, String detail, String approveLabel, String cancelLabel, Consumer<Boolean> choose);
    }

    /** Enriched request body paired with the client ID bound to the turn (null if left untouched). */
    public record EnrichedTurnBody(byte[] body, String clientId) {}

    /** Structured receipt delivered by {@link IAlphaActionCallback#onResult}. */
    public record ActionOpenReceipt(boolean switched, String resultJson, String errorCode) {}

    /** Structured native Maps control outcome mapped to {@code MapsDeviceNavigationStatus} or failure code. */
    public record MapsNavigationOutcome(JSONObject status, String failureCode, String failureMessage) {
        public static MapsNavigationOutcome ok(JSONObject status) {
            return new MapsNavigationOutcome(status, null, null);
        }

        public static MapsNavigationOutcome fail(String code, String message) {
            return new MapsNavigationOutcome(null, code, message);
        }
    }

    /** Side-effect abstraction enabling deterministic JVM tests for all launch and navigation paths. */
    public interface LaunchExecutor {
        default boolean isCurrent() { return true; }
        default ViewOrigin origin() { return null; }
        default boolean mayLaunch() {
            ViewOrigin source = origin();
            return isCurrent() && (source == null || source.turnCurrent());
        }
        boolean isSignedAlphaInstalled(String packageName);
        boolean launchAgentOpen(String packageName, String rawUri, String claimId, String payloadJson,
            Consumer<Boolean> onCallbackResult);
        default boolean launchAgentOpenWithReceipt(
            String packageName,
            String rawUri,
            String claimId,
            String payloadJson,
            Consumer<ActionOpenReceipt> onReceipt
        ) {
            return launchAgentOpen(
                packageName,
                rawUri,
                claimId,
                payloadJson,
                onReceipt == null ? null : switched -> onReceipt.accept(
                    new ActionOpenReceipt(Boolean.TRUE.equals(switched), null, null)
                )
            );
        }
        boolean launchSettingsRoute(String packageName, String route);
        default boolean launchSystemSettings(String action) {
            return false;
        }
        boolean launchPackage(String packageName);
        boolean launchHome();
        default boolean performBack() {
            return launchHome();
        }
        void collapseOverlay();
        default void collapseOverlayForBrowserPage() {
            collapseOverlay();
        }
        default void collapseOverlayForBack() {
            collapseOverlayForBrowserPage();
        }
    }

    /** Minimal agent RPC seam for claiming and settling view interactions. */
    @FunctionalInterface
    public interface AgentRpc {
        CompletableFuture<AgentChannel.Response> request(String method, String path, byte[] body);
    }

    // spec/app/assistant/index.md, "A complete reply may open one view, once, while the screen it was asked from still shows"
    public record ViewOrigin(AgentChannel channel, long epoch, BooleanSupplier turn) implements AgentRpc {
        public ViewOrigin(AgentChannel channel, long epoch) {
            this(channel, epoch, null);
        }

        public boolean turnCurrent() {
            return turn == null || turn.getAsBoolean();
        }

        public ViewOrigin(AgentChannel channel) {
            this(channel, channel == null ? 0L : channel.policy().servingEpoch());
        }

        public boolean current() {
            return channel != null && epoch > 0 && channel.policy().servingEpoch() == epoch;
        }

        @Override public CompletableFuture<AgentChannel.Response> request(String method, String path, byte[] body) {
            if (channel == null || (ROUTE_INTERACT_CLAIM.equals(path) && !turnCurrent())) {
                return CompletableFuture.completedFuture(null);
            }
            synchronized (channel.policy()) {
                return current() ? channel.request(CallerKind.RENDERER, method, path, body)
                    : CompletableFuture.completedFuture(null);
            }
        }
    }

    /** Incremental line-buffered SSE scanner extracting {@code VIEWS}, {@code BROWSER_OPEN}, and Maps handoffs. */
    public static final class SseViewScanner {
        private final String expectedClientId;
        private final String turnPrompt;
        private String turnKey;
        private String takenBrowserKey;
        private boolean terminal;
        private final ByteArrayOutputStream lineBuffer = new ByteArrayOutputStream();
        private boolean lineOverflow;
        private PreparedView latest;
        private PreparedBrowserOpen latestBrowserOpen;
        private PreparedMapsHandoff latestMapsHandoff;

        public SseViewScanner(String expectedClientId) {
            this(expectedClientId, null);
        }

        public SseViewScanner(String expectedClientId, String turnPrompt) {
            this.expectedClientId = expectedClientId;
            this.turnPrompt = turnPrompt;
        }

        public PreparedView acceptChunk(byte[] data) {
            if (data == null || data.length == 0 || expectedClientId == null || expectedClientId.isBlank()) {
                return null;
            }
            PreparedView found = null;
            int start = 0;
            for (int end = 0; end < data.length; end++) {
                if (data[end] != '\n') continue;
                appendBounded(data, start, end - start);
                PreparedView parsed = flushLine();
                if (parsed != null) found = parsed;
                start = end + 1;
            }
            appendBounded(data, start, data.length - start);
            return found;
        }

        public PreparedView finish() {
            return flushLine();
        }

        public PreparedView latest() {
            return latest;
        }

        public PreparedBrowserOpen latestBrowserOpen() {
            return latestBrowserOpen;
        }

        // spec/app/browser/index.md, "Story: Let the agent open a page"
        public PreparedBrowserOpen takeBrowserOpen(boolean ended) {
            var open = latestBrowserOpen;
            if (open == null || open.requestKey().equals(takenBrowserKey) || (!open.atOnce() && !(terminal && ended))) return null;
            takenBrowserKey = open.requestKey();
            return open;
        }

        public boolean hasHandoff() {
            return latest != null || latestBrowserOpen != null;
        }

        public PreparedMapsHandoff latestMapsHandoff() {
            return latestMapsHandoff;
        }

        private void appendBounded(byte[] data, int offset, int length) {
            if (length <= 0 || lineOverflow) return;
            if (lineBuffer.size() + length > MAX_SSE_LINE_BYTES) {
                lineBuffer.reset();
                lineOverflow = true;
                return;
            }
            lineBuffer.write(data, offset, length);
        }

        private PreparedView flushLine() {
            boolean dropped = lineOverflow;
            lineOverflow = false;
            if (dropped || lineBuffer.size() == 0) {
                lineBuffer.reset();
                return null;
            }
            String line = new String(lineBuffer.toByteArray(), StandardCharsets.UTF_8).trim();
            lineBuffer.reset();
            return acceptEvent(parseSsePayloadObject(line));
        }

        /** The stored reply can be announced without message IDs before the same actions arrive on done. */
        public PreparedView acceptEvent(JSONObject obj) {
            if (terminal || obj == null || obj.optBoolean("provisional", false)) return null;
            String type = obj.optString("type", "");
            if ("error".equals(type) || !obj.optString("failureKind", "").isBlank() || obj.has("cutOffEffect")) {
                terminal = true;
                latestBrowserOpen = null;
                return null;
            }
            if (!"reply_ready".equals(type)) {
                if (!type.isEmpty() && !"done".equals(type) && !"message".equals(type) && !"final".equals(type)) return null;
                terminal = !type.isEmpty() || obj.has("actionResults");
            }
            JSONArray actionResults = obj.optJSONArray("actionResults");
            if (actionResults == null || actionResults.length() == 0) return null;
            if (turnKey == null) turnKey = extractTurnKey(obj, UUID.randomUUID().toString());
            PreparedBrowserOpen browserOpen = extractPreparedBrowserOpen(actionResults, expectedClientId, turnKey);
            if (browserOpen != null) {
                latestBrowserOpen = browserOpen;
            }
            PreparedMapsHandoff mapsHandoff = extractPreparedMapsHandoff(actionResults, expectedClientId, turnKey);
            if (mapsHandoff != null) {
                latestMapsHandoff = mapsHandoff;
            }
            PreparedView prepared = extractPreparedView(actionResults, expectedClientId, turnKey, turnPrompt);
            if (prepared == null || (latest != null && latest.requestId().equals(prepared.requestId()))) return null;
            latest = prepared;
            return prepared;
        }
    }

    private record AppFamily(String appKey, List<String> viewIds) {}

    private static final List<AppFamily> APP_FAMILIES = List.of(
        new AppFamily("phone", List.of("phone")),
        new AppFamily("messages", List.of("messages")),
        new AppFamily("inbox", List.of("inbox")),
        new AppFamily("telegram", List.of("telegram", "telegram-saved-messages")),
        new AppFamily("slack", List.of("slack")),
        new AppFamily("signal", List.of("signal")),
        new AppFamily("calendar", List.of("calendar")),
        new AppFamily("clock", List.of("clock", "world", "alarms", "timers", "stopwatch")),
        new AppFamily("reminders", List.of("reminders", "new-reminder")),
        new AppFamily("browser", List.of("browser", "bookmarks", "browser-history")),
        new AppFamily("camera", List.of("camera")),
        new AppFamily("photos", List.of("photos", "photo-library", "albums")),
        new AppFamily("maps", List.of("maps")),
        new AppFamily("notes", List.of("notes")),
        new AppFamily("contacts", List.of("contacts")),
        new AppFamily("drive", List.of("drive")),
        new AppFamily("files", List.of("files", "downloads", "all-files", "documents", "files-trash")),
        new AppFamily("workflows", List.of("workflows")),
        new AppFamily("wallet", List.of("wallet")),
        new AppFamily("assistant", List.of("assistant", "chats")),
        new AppFamily("settings", List.of(
            "settings", "account", "billing", "ai", "google", "updates",
            "passwords", "provider-keys", "sandboxed-play", "linux-terminal",
            "general", "display", "sound", "notifications", "battery", "privacy", "permissions"
        ))
    );

    private static final Map<String, ViewTarget> VIEW_TARGETS = buildViewTargets();

    private static final ExecutorService VIEW_EXECUTOR = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "AlphaHeadlessViewOpen");
        thread.setDaemon(true);
        return thread;
    });

    private static final Set<String> CLAIMED_REQUEST_IDS = Collections.synchronizedSet(
        Collections.newSetFromMap(new LinkedHashMap<String, Boolean>(64, 0.75f, false) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                return size() > MAX_RECENT_REQUEST_IDS;
            }
        })
    );

    private static final Set<String> CLAIMED_BROWSER_OPEN_KEYS = Collections.synchronizedSet(
        Collections.newSetFromMap(new LinkedHashMap<String, Boolean>(64, 0.75f, false) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                return size() > MAX_RECENT_REQUEST_IDS;
            }
        })
    );

    private static final Map<String, Long> RECENT_HANDOFF_MS = new LinkedHashMap<String, Long>(64, 0.75f, false) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > MAX_RECENT_REQUEST_IDS;
        }
    };

    private static final ConcurrentHashMap<String, AtomicLong> TURN_EPOCHS = new ConcurrentHashMap<>();

    private record ViewFeed(ViewOrigin origin, String clientId) {}
    private static final Map<ViewFeed, String> ACTIVE_VIEW_FEED_SUBSCRIPTIONS = new LinkedHashMap<>();
    private static final long LAST_LAUNCHED_VIEW_WINDOW_MS = 180_000L;
    private record RecentView(String id, long atNanos, ViewOrigin origin) {}
    private static volatile RecentView lastLaunchedView;

    private AlphaHeadlessViewOpenHandler() {}

    private static Map<String, ViewTarget> buildViewTargets() {
        Map<String, ViewTarget> map = new LinkedHashMap<>();
        register(map, new ViewTarget("home", "home", "/", null, true), "home screen", "launcher");
        register(map, new ViewTarget("back", "back", "/", null, false), "go back", "previous", "previous screen");
        register(map, new ViewTarget("phone", "phone", "/", null, false), "dialer", "keypad");
        register(map, new ViewTarget("messages", "messages", "/", null, false), "sms", "texts");
        register(map, new ViewTarget("contacts", "contacts", "/", null, false), "people");
        register(map, new ViewTarget("inbox", "inbox", "/", null, false), "mail", "email", "gmail");
        register(map, new ViewTarget("telegram", "telegram", "/", null, false));
        register(map, new ViewTarget("telegram-saved-messages", "telegram", "/saved", null, false),
            "saved messages", "saved-messages", "telegram saved messages", "saved messages chat");
        register(map, new ViewTarget("slack", "slack", "/", null, false));
        register(map, new ViewTarget("signal", "signal", "/", null, false));
        register(map, new ViewTarget("calendar", "calendar", "/", null, false), "schedule");
        register(map, new ViewTarget("clock", "clock", "/", null, false));
        register(map, new ViewTarget("world", "clock", "/world", null, false), "world_clock", "world clock");
        register(map, new ViewTarget("alarms", "clock", "/alarms", null, false), "alarm");
        register(map, new ViewTarget("timers", "clock", "/timers", null, false), "timer");
        register(map, new ViewTarget("stopwatch", "clock", "/stopwatch", null, false));
        register(map, new ViewTarget("reminders", "reminders", "/", null, false), "reminder", "tasks", "todo", "to-do");
        register(map, new ViewTarget("new-reminder", "reminders", "/new", null, false),
            "new_reminder", "new reminder", "reminder form", "add reminder");
        register(map, new ViewTarget("browser", "browser", "/", null, false), "web");
        register(map, new ViewTarget("bookmarks", "browser", "/bookmarks", null, false),
            "browser bookmarks", "saved pages");
        register(map, new ViewTarget("browser-history", "browser", "/history", null, false),
            "browser history", "browsing history", "web history", "sites visited");
        register(map, new ViewTarget("camera", "camera", "/", null, false));
        register(map, new ViewTarget("photos", "photos", "/", null, false));
        register(map, new ViewTarget("photo-library", "photos", "/library", null, false),
            "photo library", "photo grid", "all photos");
        register(map, new ViewTarget("albums", "photos", "/albums", null, false), "photo albums");
        register(map, new ViewTarget("maps", "maps", "/", null, false));
        register(map, new ViewTarget("notes", "notes", "/", null, false), "notes-editor");
        register(map, new ViewTarget("drive", "drive", "/", null, false), "google drive");
        register(map, new ViewTarget("files", "files", "/", null, false));
        register(map, new ViewTarget("downloads", "files", "/downloads", null, false));
        register(map, new ViewTarget("all-files", "files", "/browse", null, false), "all files");
        register(map, new ViewTarget("documents", "files", "/documents", null, false));
        register(map, new ViewTarget("files-trash", "files", "/trash", null, false), "files trash", "trash");
        register(map, new ViewTarget("workflows", "workflows", "/", null, false), "automations");
        register(map, new ViewTarget("wallet", "wallet", "/", null, false));
        register(map, new ViewTarget("assistant", "assistant", "/", null, false), "ask alpha");
        register(map, new ViewTarget("settings", "settings", "/", "hub", false), "alpha settings", "os_settings");
        register(map, new ViewTarget("account", "settings", "/", "account", false), "account settings", "alpha account");
        register(map, new ViewTarget("billing", "settings", "/", "account", false), "billing settings", "plan");
        register(map, new ViewTarget("google", "settings", "/", "google", false), "google settings", "google account");
        register(map, new ViewTarget("ai", "settings", "/", "local-ai", false),
            "ai settings", "ai provider", "language model", "ai voice", "local ai");
        register(map, new ViewTarget("updates", "settings", "/", "updates", false),
            "alpha updates", "software update", "app update", "check for updates");
        register(map, new ViewTarget("passwords", "settings", "/", "passwords", false),
            "password", "password vault", "passwords settings", "saved passwords", "vault");
        register(map, new ViewTarget("provider-keys", "settings", "/", "provider-keys", false),
            "provider keys", "api keys", "api key", "byok", "model keys");
        register(map, new ViewTarget("sandboxed-play", "settings", "/", "sandboxed-play", false),
            "sandboxed play", "google play", "google play store", "play store", "app store", "apps store", "play services");
        register(map, new ViewTarget("linux-terminal", "settings", "/", "linux-terminal", false),
            "linux terminal", "linux", "terminal", "cli bridge");
        register(map, new ViewTarget("notifications", "settings", "/", "notifications", false),
            "notifications settings", "alerts");
        register(map, new ViewTarget("display", "settings", "/", "themes", false,
            Settings.ACTION_DISPLAY_SETTINGS, null), "display settings");
        register(map, new ViewTarget("privacy", "settings", "/", "phone-use", false,
            Settings.ACTION_PRIVACY_SETTINGS, null), "privacy settings");
        register(map, new ViewTarget("permissions", "settings", "/", "phone-use", false,
            Settings.ACTION_APPLICATION_SETTINGS, null),
            "app permissions", "permission settings", "access");
        register(map, new ViewTarget("general", "settings", "/", "hub", false,
            Settings.ACTION_SETTINGS, null), "general settings");
        register(map, new ViewTarget("sound", "settings", "/", "hub", false,
            Settings.ACTION_SOUND_SETTINGS, null), "sound settings");
        register(map, new ViewTarget("battery", "settings", "/", "hub", false,
            Intent.ACTION_POWER_USAGE_SUMMARY, Settings.ACTION_BATTERY_SAVER_SETTINGS),
            "battery settings", "battery saver");
        register(map, new ViewTarget("chats", "assistant", "/chats", null, false),
            "ask alpha chats", "previous chats", "chat history", "past chats");
        return Collections.unmodifiableMap(map);
    }

    private static Map<String, String> buildPackageToObservationView() {
        Map<String, String> map = new LinkedHashMap<>();
        registerPackageViews(map, "notes", "ai.alphacompute.native.notes", "ai.alphacompute.notes");
        registerPackageViews(map, "calendar", "ai.alphacompute.native.calendar", "ai.alphacompute.calendar");
        registerPackageViews(map, "inbox", "ai.alphacompute.native.inbox", "ai.alphacompute.inbox");
        registerPackageViews(map, "clock", "ai.alphacompute.native.clock", "ai.alphacompute.clock");
        registerPackageViews(map, "contacts", "ai.alphacompute.native.contacts", "ai.alphacompute.contacts");
        registerPackageViews(map, "messages", "ai.alphacompute.native.messages", "ai.alphacompute.messages");
        registerPackageViews(map, "phone", "ai.alphacompute.native.phone", "ai.alphacompute.phone");
        registerPackageViews(map, "maps", "ai.alphacompute.native.maps", "ai.alphacompute.maps");
        registerPackageViews(map, "browser", "ai.alphacompute.native.browser", "ai.alphacompute.browser");
        registerPackageViews(map, "photos", "ai.alphacompute.native.photos", "ai.alphacompute.photos");
        registerPackageViews(map, "camera", "ai.alphacompute.native.camera", "ai.alphacompute.camera");
        registerPackageViews(map, "files", "ai.alphacompute.native.files", "ai.alphacompute.files");
        registerPackageViews(map, "wallet", "ai.alphacompute.native.wallet", "ai.alphacompute.wallet");
        registerPackageViews(map, "reminders", "ai.alphacompute.native.reminders", "ai.alphacompute.reminders");
        registerPackageViews(map, "slack", "ai.alphacompute.native.slack", "ai.alphacompute.slack");
        registerPackageViews(map, "telegram", "ai.alphacompute.native.telegram", "ai.alphacompute.telegram");
        registerPackageViews(map, "signal", "ai.alphacompute.native.signal", "ai.alphacompute.signal");
        registerPackageViews(map, "workflows", "ai.alphacompute.native.workflows", "ai.alphacompute.workflows");
        registerPackageViews(map, "assistant", "ai.alphacompute.native.assistant", "ai.alphacompute.assistant");
        registerPackageViews(map, "settings", OS_SETTINGS_PACKAGE, "ai.alphacompute.settings", "com.android.settings");
        return Collections.unmodifiableMap(map);
    }

    private static void registerPackageViews(Map<String, String> map, String viewId, String... packageNames) {
        for (String pkg : packageNames) {
            if (pkg != null && !pkg.isBlank()) {
                map.put(pkg.trim(), viewId);
            }
        }
    }

    private static void register(Map<String, ViewTarget> map, ViewTarget target, String... aliases) {
        map.put(target.canonicalViewId(), target);
        if (aliases != null) {
            for (String alias : aliases) {
                if (alias != null && !alias.isBlank()) {
                    map.put(alias.trim().toLowerCase(Locale.ROOT), target);
                }
            }
        }
    }

    /** Generates a schema-valid view renderer client ID for a Headless Core session. */
    public static String newClientId() {
        return "alpha-headless-" + UUID.randomUUID();
    }

    /** Resolves an Alpha logical view ID, subview ID, or alias to its canonical target metadata. */
    public static ViewTarget resolveViewRoute(String rawViewId) {
        if (rawViewId == null || rawViewId.isBlank()) return null;
        String normalized = rawViewId.trim().toLowerCase(Locale.ROOT);
        ViewTarget direct = VIEW_TARGETS.get(normalized);
        if (direct != null) return direct;
        if (normalized.startsWith("native_")) {
            return VIEW_TARGETS.get(normalized.substring("native_".length()));
        }
        return null;
    }

    /** A request for the app alone needs no additional information from the current app or a sensor. */
    public static boolean openingApp(String words) {
        if (words == null) return false;
        var request = APP_REQUEST.matcher(words.trim());
        if (!request.matches()) return false;
        String name = request.group(1);
        for (AppFamily family : APP_FAMILIES) {
            if (family.appKey().equalsIgnoreCase(name)) return true;
        }
        return false;
    }

    /** Resolves the logical app key for {@code rawViewId}, or null if not an Alpha view alias. */
    public static String resolveAppKeyForView(String rawViewId) {
        ViewTarget target = resolveViewRoute(rawViewId);
        return target == null || target.home() ? null : target.appKey();
    }

    /** True when {@code method} and {@code path} target a Resident Agent conversation turn endpoint. */
    public static boolean isConversationTurnRequest(String method, String path) {
        if (method == null || path == null || !"POST".equalsIgnoreCase(method.trim())) return false;
        String bare = path.trim();
        int query = bare.indexOf('?');
        if (query >= 0) bare = bare.substring(0, query);
        return CONVERSATION_MESSAGES_PATH.matcher(bare).matches();
    }

    /** Computes the schema-valid list of view IDs openable on this Headless Core device. */
    public static List<String> computeAvailableUiViews(Context context, AlphaSuitePolicy policy) {
        if (context == null || policy == null) return List.of("home", "back");
        Context appContext = context.getApplicationContext();
        return computeAvailableUiViews(policy, pkg -> isInstalledSignedPackage(appContext, pkg));
    }

    /** Pure overload computing {@code voiceUi.uiViews} from {@code policy} and an installation predicate. */
    public static List<String> computeAvailableUiViews(AlphaSuitePolicy policy, Predicate<String> isSignedInstalled) {
        LinkedHashSet<String> views = new LinkedHashSet<>();
        views.add("home");
        views.add("back");
        if (policy == null || isSignedInstalled == null) {
            return List.copyOf(views);
        }
        for (AppFamily family : APP_FAMILIES) {
            List<AlphaSuitePolicy.AppRule> candidates = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, family.appKey());
            boolean installed = false;
            for (AlphaSuitePolicy.AppRule candidate : candidates) {
                if (isSignedInstalled.test(candidate.applicationId())) {
                    installed = true;
                    break;
                }
            }
            if (!installed) continue;
            for (String viewId : family.viewIds()) {
                if (views.size() >= MAX_UI_VIEWS) break;
                if (VIEW_ID_PATTERN.matcher(viewId).matches()) {
                    views.add(viewId);
                }
            }
        }
        return List.copyOf(views);
    }

    /** Enriches an in-process Headless Core turn payload with view delivery, timezone, local day, and fail-closed location. */
    public static boolean enrichTurnPayload(Context context, JSONObject payload, String clientId, String turnText) {
        if (context == null || payload == null || !BuildConfig.ALPHA_CORE_HEADLESS) return false;
        Context appContext = context.getApplicationContext();
        JSONObject existingMetadata = payload.optJSONObject("metadata");
        boolean sensitive = isTurnSensitive(appContext, existingMetadata);
        var location = AlphaHeadlessLocationProvider.request(appContext, sensitive || openingApp(turnText));
        AlphaSuitePolicy policy = AlphaSuitePolicyLoader.load(appContext);
        List<String> uiViews = computeAvailableUiViews(appContext, policy);
        String timeZoneId = currentTimeZoneId();
        String localDay = currentLocalDay(timeZoneId);

        String foregroundView = resolveCurrentForegroundView(appContext, existingMetadata, policy);
        boolean askBeforeActing = AlphaOverlayChatClient.queryAskBeforeActingEnabled(appContext);
        JSONObject phoneStatus = sensitive || (existingMetadata != null && existingMetadata.has("phoneStatus"))
            ? null : AlphaHeadlessPhoneStatus.readPhoneStatusJson(appContext, turnText);
        JSONArray notesFolders = !sensitive
            && (existingMetadata == null || !existingMetadata.has("notesFolders"))
            && wantsNotesFolders(foregroundView, turnText)
            ? readNotesFoldersJson(appContext)
            : null;
        boolean enriched = enrichTurnPayload(
            payload,
            clientId,
            uiViews,
            timeZoneId,
            localDay,
            location.getNow(null),
            sensitive,
            foregroundView,
            askBeforeActing,
            phoneStatus,
            notesFolders
        );
        if (clientId != null && CLIENT_ID_PATTERN.matcher(clientId).matches()) {
            bumpTurnEpoch(clientId);
            ensureViewInteractFeed(appContext, clientId);
        }
        return enriched;
    }

    /** Pure overload enriching {@code payload.metadata} without clobbering existing caller view delivery metadata. */
    public static boolean enrichTurnPayload(
        JSONObject payload,
        String clientId,
        List<String> uiViews,
        String timeZoneId
    ) {
        return enrichTurnPayload(payload, clientId, uiViews, timeZoneId, null, null, false, null, false);
    }

    /** Pure overload enriching {@code payload.metadata} with view delivery, timezone, day, location, and active foreground view. */
    public static boolean enrichTurnPayload(
        JSONObject payload,
        String clientId,
        List<String> uiViews,
        String timeZoneId,
        String localDay,
        AlphaHeadlessLocationProvider.LocationFix locationFix,
        boolean sensitive,
        String foregroundView
    ) {
        return enrichTurnPayload(
            payload,
            clientId,
            uiViews,
            timeZoneId,
            localDay,
            locationFix,
            sensitive,
            foregroundView,
            false
        );
    }

    /** Pure overload enriching {@code payload.metadata} with view delivery, timezone, day, location, foreground view, and askFirst. */
    public static boolean enrichTurnPayload(
        JSONObject payload,
        String clientId,
        List<String> uiViews,
        String timeZoneId,
        String localDay,
        AlphaHeadlessLocationProvider.LocationFix locationFix,
        boolean sensitive,
        String foregroundView,
        boolean askBeforeActing
    ) {
        return enrichTurnPayload(
            payload,
            clientId,
            uiViews,
            timeZoneId,
            localDay,
            locationFix,
            sensitive,
            foregroundView,
            askBeforeActing,
            null
        );
    }

    /** Pure overload enriching {@code payload.metadata} with view delivery, timezone, day, location, foreground view, askFirst, and phoneStatus. */
    public static boolean enrichTurnPayload(
        JSONObject payload,
        String clientId,
        List<String> uiViews,
        String timeZoneId,
        String localDay,
        AlphaHeadlessLocationProvider.LocationFix locationFix,
        boolean sensitive,
        String foregroundView,
        boolean askBeforeActing,
        JSONObject phoneStatus
    ) {
        return enrichTurnPayload(
            payload,
            clientId,
            uiViews,
            timeZoneId,
            localDay,
            locationFix,
            sensitive,
            foregroundView,
            askBeforeActing,
            phoneStatus,
            null
        );
    }

    /** Pure overload enriching {@code payload.metadata} with view delivery, timezone, day, location, foreground view, askFirst, phoneStatus, and notesFolders. */
    public static boolean enrichTurnPayload(
        JSONObject payload,
        String clientId,
        List<String> uiViews,
        String timeZoneId,
        String localDay,
        AlphaHeadlessLocationProvider.LocationFix locationFix,
        boolean sensitive,
        String foregroundView,
        boolean askBeforeActing,
        JSONObject phoneStatus,
        JSONArray notesFolders
    ) {
        if (payload == null) return false;
        boolean changed = false;
        try {
            JSONObject metadata = payload.optJSONObject("metadata");
            if (metadata == null) {
                metadata = new JSONObject();
                payload.put("metadata", metadata);
            }
            if (clientId != null && CLIENT_ID_PATTERN.matcher(clientId).matches()
                && uiViews != null && !uiViews.isEmpty()
                && !metadata.has("viewDelivery") && !metadata.has("voiceUi")) {
                JSONArray viewsArray = new JSONArray();
                LinkedHashSet<String> deduped = new LinkedHashSet<>();
                for (String viewId : uiViews) {
                    if (viewId != null && VIEW_ID_PATTERN.matcher(viewId).matches() && deduped.add(viewId)) {
                        viewsArray.put(viewId);
                        if (deduped.size() >= MAX_UI_VIEWS) break;
                    }
                }
                if (viewsArray.length() > 0) {
                    JSONObject voiceUi = new JSONObject()
                        .put("viewDelivery", VIEW_DELIVERY_COMPLETED_ACTION)
                        .put("uiClientId", clientId)
                        .put("uiViews", viewsArray);
                    if (deduped.contains("notes")) {
                        voiceUi.put("uiNotesEditor", NOTES_EDITOR_PROTOCOL);
                    }
                    if (isValidZoneName(timeZoneId)) {
                        voiceUi.put("uiTimeZone", timeZoneId.trim());
                    }
                    metadata.put("viewDelivery", VIEW_DELIVERY_COMPLETED_ACTION);
                    metadata.put("viewClientId", clientId);
                    metadata.put("voiceUi", voiceUi);
                    changed = true;
                }
            }
            if (attachLocationAndTimeMetadata(metadata, timeZoneId, localDay, locationFix, sensitive, foregroundView)) {
                changed = true;
            }
            if (attachPhoneStatusMetadata(metadata, phoneStatus, sensitive)) {
                changed = true;
            }
            if (attachNotesFoldersMetadata(metadata, notesFolders, sensitive)) {
                changed = true;
            }
            if (askBeforeActing && !Boolean.TRUE.equals(metadata.opt("askBeforeActing"))) {
                metadata.put("askBeforeActing", true);
                changed = true;
            }
            return changed;
        } catch (JSONException invalid) {
            return false;
        }
    }

    /** Whether this turn should include the owner's device-created note folders in {@code metadata.notesFolders}. */
    static boolean wantsNotesFolders(String foregroundView, String turnText) {
        return turnText == null || (("notes".equals(normalizeObservationView(foregroundView))
            || NOTES_FOLDER_UTTERANCE.matcher(turnText).find()) && !openingApp(turnText));
    }

    /** Validates and deduplicates raw note folders against the agent schema ({@code [{id, name}]}). */
    static JSONArray sanitizeNotesFolders(JSONArray raw) {
        if (raw == null) return null;
        JSONArray out = new JSONArray();
        LinkedHashSet<String> seenIds = new LinkedHashSet<>();
        LinkedHashSet<String> seenNames = new LinkedHashSet<>();
        for (int i = 0; i < raw.length() && out.length() < MAX_NOTES_FOLDERS; i++) {
            JSONObject item = raw.optJSONObject(i);
            if (item == null) continue;
            Object rawId = item.opt("id");
            Object rawName = item.opt("name");
            if (!(rawId instanceof String idStr) || !(rawName instanceof String nameStr)) continue;
            String id = idStr.trim();
            if (!NOTES_FOLDER_ID_PATTERN.matcher(id).matches()) continue;
            String name = WHITESPACE_RUN.matcher(nameStr).replaceAll(" ").trim();
            if (name.isEmpty() || name.length() > MAX_NOTES_FOLDER_NAME_LENGTH) continue;
            boolean hasControl = name.codePoints().anyMatch(cp -> Character.isISOControl(cp) || cp == 0);
            if (hasControl) continue;
            String nameKey = Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
            if (!seenIds.add(id) || !seenNames.add(nameKey)) continue;
            try {
                out.put(new JSONObject().put("id", id).put("name", name));
            } catch (JSONException ignored) {
            }
        }
        return out;
    }

    /** Reads the signed-in owner's note folder list from native Notes via signature-protected IPC. */
    static JSONArray readNotesFoldersJson(Context appContext) {
        if (appContext == null || !AlphaIpcContract.isInteractiveAndUnlocked(appContext)) return null;
        AlphaAgentService.Session owner = AlphaAgentService.servingSession(appContext);
        if (owner == null || owner.ownerScope() == null || owner.ownerScope().isBlank()) return null;
        try {
            PackageManager pm = appContext.getPackageManager();
            if (pm == null) return null;
            var provider = pm.resolveContentProvider(NOTES_FOLDERS_AUTHORITY, 0);
            if (provider == null || !NATIVE_NOTES_PACKAGE.equals(provider.packageName)
                || !AlphaIpcContract.hasCoreSignature(appContext, NATIVE_NOTES_PACKAGE)) {
                return null;
            }
            Uri uri = new Uri.Builder().scheme("content").authority(NOTES_FOLDERS_AUTHORITY).build();
            Bundle reply = appContext.getContentResolver().call(uri, NOTES_FOLDERS_METHOD, owner.ownerScope(), null);
            if (reply == null) return null;
            String rawJson = reply.getString(NOTES_FOLDERS_KEY);
            if (rawJson == null) return null;
            return sanitizeNotesFolders(new JSONArray(rawJson));
        } catch (JSONException | RuntimeException unavailable) {
            return null;
        }
    }

    /** Attaches {@code metadata.notesFolders} only when non-sensitive and not already supplied by caller. */
    public static boolean attachNotesFoldersMetadata(JSONObject metadata, JSONArray notesFolders, boolean sensitive) {
        if (metadata == null || notesFolders == null) return false;
        JSONObject existingObs = metadata.optJSONObject("observation");
        boolean effectiveSensitive = sensitive || (existingObs != null && existingObs.optBoolean("sensitive", false));
        if (effectiveSensitive || metadata.has("notesFolders")) return false;
        JSONArray clean = sanitizeNotesFolders(notesFolders);
        if (clean == null) return false;
        try {
            metadata.put("notesFolders", clean);
            return true;
        } catch (JSONException ignored) {
            return false;
        }
    }

    /** Attaches {@code metadata.phoneStatus} only when non-sensitive and not already supplied by caller. */
    public static boolean attachPhoneStatusMetadata(JSONObject metadata, JSONObject phoneStatus, boolean sensitive) {
        if (metadata == null || phoneStatus == null || phoneStatus.length() == 0) return false;
        JSONObject existingObs = metadata.optJSONObject("observation");
        boolean effectiveSensitive = sensitive || (existingObs != null && existingObs.optBoolean("sensitive", false));
        if (effectiveSensitive || metadata.has("phoneStatus")) return false;
        try {
            metadata.put("phoneStatus", phoneStatus);
            return true;
        } catch (JSONException ignored) {
            return false;
        }
    }

    /** Attaches timezone, local day, fail-closed location, and active foreground view to {@code metadata} and {@code metadata.observation}. */
    public static boolean attachLocationAndTimeMetadata(
        JSONObject metadata,
        String timeZoneId,
        String localDay,
        AlphaHeadlessLocationProvider.LocationFix locationFix,
        boolean sensitive,
        String foregroundView
    ) {
        if (metadata == null) return false;
        boolean changed = false;
        String cleanZone = isValidZoneName(timeZoneId) ? timeZoneId.trim() : null;
        String cleanDay = isValidLocalDay(localDay) ? localDay.trim() : null;
        JSONObject existingObs = metadata.optJSONObject("observation");
        boolean effectiveSensitive = sensitive || (existingObs != null && existingObs.optBoolean("sensitive", false));
        AlphaHeadlessLocationProvider.LocationFix safeFix = effectiveSensitive ? null : locationFix;
        try {
            if (cleanZone != null && !metadata.has("timezone")) {
                metadata.put("timezone", cleanZone);
                changed = true;
            }
            if (cleanDay != null && !metadata.has("day")) {
                metadata.put("day", cleanDay);
                changed = true;
            }
            JSONObject topLevelLoc = safeFix == null ? null : AlphaHeadlessLocationProvider.toLocationJson(safeFix);
            if (topLevelLoc != null && !metadata.has("location")) {
                metadata.put("location", topLevelLoc);
                changed = true;
            }
            JSONObject obsLoc = toObservationLocationJson(safeFix);
            String explicitView = normalizeObservationView(foregroundView);
            if (existingObs != null) {
                if (explicitView != null
                    && !OBSERVATION_VIEW_HOME.equals(explicitView)
                    && OBSERVATION_VIEW_HOME.equals(existingObs.optString("view", ""))) {
                    existingObs.put("view", explicitView);
                    changed = true;
                }
                if (cleanZone != null && !existingObs.has("timeZone")) {
                    existingObs.put("timeZone", cleanZone);
                    changed = true;
                }
                if (obsLoc != null && !existingObs.has("location")) {
                    existingObs.put("location", obsLoc);
                    changed = true;
                }
            } else {
                String resolvedView = explicitView != null
                    ? explicitView
                    : resolveForegroundObservationView(metadata, null, null, null, null);
                boolean hasNonHomeView = !OBSERVATION_VIEW_HOME.equals(resolvedView);
                if (cleanZone != null || obsLoc != null || hasNonHomeView) {
                    JSONObject observation = new JSONObject()
                        .put("view", resolvedView)
                        .put("revision", 1)
                        .put("sensitive", effectiveSensitive);
                    if (cleanZone != null) {
                        observation.put("timeZone", cleanZone);
                    }
                    if (obsLoc != null) {
                        observation.put("location", obsLoc);
                    }
                    metadata.put("observation", observation);
                    changed = true;
                }
            }
        } catch (JSONException ignored) {
            return changed;
        }
        return changed;
    }

    /** Enriches a Binder-forwarded conversation turn body when running Headless Core. */
    public static EnrichedTurnBody enrichTurnBodyBytes(
        Context context,
        AlphaSuitePolicy policy,
        String method,
        String path,
        byte[] body
    ) {
        if (context == null || !BuildConfig.ALPHA_CORE_HEADLESS || body == null || body.length == 0
            || !isConversationTurnRequest(method, path)) {
            return new EnrichedTurnBody(body, null);
        }
        Context appContext = context.getApplicationContext();
        JSONObject existingMetadata = extractTurnMetadata(body);
        String turnText = extractTurnText(body);
        boolean sensitive = isTurnSensitive(appContext, existingMetadata);
        var location = AlphaHeadlessLocationProvider.request(appContext, sensitive || openingApp(turnText));
        AlphaSuitePolicy effectivePolicy = policy != null ? policy : AlphaSuitePolicyLoader.load(appContext);
        List<String> uiViews = computeAvailableUiViews(appContext, effectivePolicy);
        String timeZoneId = currentTimeZoneId();
        String localDay = currentLocalDay(timeZoneId);

        String foregroundView = resolveCurrentForegroundView(appContext, existingMetadata, effectivePolicy);
        boolean askBeforeActing = AlphaOverlayChatClient.queryAskBeforeActingEnabled(appContext);
        JSONObject phoneStatus = sensitive || (existingMetadata != null && existingMetadata.has("phoneStatus"))
            ? null : AlphaHeadlessPhoneStatus.readPhoneStatusJson(appContext, turnText);
        JSONArray notesFolders = !sensitive
            && (existingMetadata == null || !existingMetadata.has("notesFolders"))
            && wantsNotesFolders(foregroundView, turnText)
            ? readNotesFoldersJson(appContext)
            : null;
        EnrichedTurnBody enriched = enrichTurnBodyBytes(
            method,
            path,
            body,
            newClientId(),
            uiViews,
            timeZoneId,
            localDay,
            location.getNow(null),
            sensitive,
            foregroundView,
            askBeforeActing,
            phoneStatus,
            notesFolders
        );
        String boundClientId = enriched.clientId();
        if (boundClientId != null && CLIENT_ID_PATTERN.matcher(boundClientId).matches()) {
            bumpTurnEpoch(boundClientId);
            ensureViewInteractFeed(appContext, boundClientId);
        } else {
            String existingClientId = extractBoundClientId(enriched.body());
            if (existingClientId != null && existingClientId.startsWith("alpha-headless-")) {
                bumpTurnEpoch(existingClientId);
                ensureViewInteractFeed(appContext, existingClientId);
            }
        }
        return enriched;
    }

    /** Pure overload enriching JSON turn bytes when the caller omitted view-delivery metadata. */
    public static EnrichedTurnBody enrichTurnBodyBytes(
        String method,
        String path,
        byte[] body,
        String clientId,
        List<String> uiViews,
        String timeZoneId
    ) {
        return enrichTurnBodyBytes(method, path, body, clientId, uiViews, timeZoneId, null, null, false, null);
    }

    /** Pure overload enriching JSON turn bytes with view delivery, timezone, day, location, and active foreground view. */
    public static EnrichedTurnBody enrichTurnBodyBytes(
        String method,
        String path,
        byte[] body,
        String clientId,
        List<String> uiViews,
        String timeZoneId,
        String localDay,
        AlphaHeadlessLocationProvider.LocationFix locationFix,
        boolean sensitive,
        String foregroundView
    ) {
        return enrichTurnBodyBytes(
            method,
            path,
            body,
            clientId,
            uiViews,
            timeZoneId,
            localDay,
            locationFix,
            sensitive,
            foregroundView,
            false
        );
    }

    /** Pure overload enriching JSON turn bytes with view delivery, timezone, day, location, foreground view, and askFirst. */
    public static EnrichedTurnBody enrichTurnBodyBytes(
        String method,
        String path,
        byte[] body,
        String clientId,
        List<String> uiViews,
        String timeZoneId,
        String localDay,
        AlphaHeadlessLocationProvider.LocationFix locationFix,
        boolean sensitive,
        String foregroundView,
        boolean askBeforeActing
    ) {
        return enrichTurnBodyBytes(
            method,
            path,
            body,
            clientId,
            uiViews,
            timeZoneId,
            localDay,
            locationFix,
            sensitive,
            foregroundView,
            askBeforeActing,
            null
        );
    }

    /** Pure overload enriching JSON turn bytes with view delivery, timezone, day, location, foreground view, askFirst, and phoneStatus. */
    public static EnrichedTurnBody enrichTurnBodyBytes(
        String method,
        String path,
        byte[] body,
        String clientId,
        List<String> uiViews,
        String timeZoneId,
        String localDay,
        AlphaHeadlessLocationProvider.LocationFix locationFix,
        boolean sensitive,
        String foregroundView,
        boolean askBeforeActing,
        JSONObject phoneStatus
    ) {
        return enrichTurnBodyBytes(
            method,
            path,
            body,
            clientId,
            uiViews,
            timeZoneId,
            localDay,
            locationFix,
            sensitive,
            foregroundView,
            askBeforeActing,
            phoneStatus,
            null
        );
    }

    /** Pure overload enriching JSON turn bytes with view delivery, timezone, day, location, foreground view, askFirst, phoneStatus, and notesFolders. */
    public static EnrichedTurnBody enrichTurnBodyBytes(
        String method,
        String path,
        byte[] body,
        String clientId,
        List<String> uiViews,
        String timeZoneId,
        String localDay,
        AlphaHeadlessLocationProvider.LocationFix locationFix,
        boolean sensitive,
        String foregroundView,
        boolean askBeforeActing,
        JSONObject phoneStatus,
        JSONArray notesFolders
    ) {
        if (body == null || body.length == 0 || !isConversationTurnRequest(method, path)) {
            return new EnrichedTurnBody(body, null);
        }
        try {
            JSONObject payload = new JSONObject(new String(body, StandardCharsets.UTF_8));
            JSONObject beforeMeta = payload.optJSONObject("metadata");
            boolean hadViewDelivery = beforeMeta != null && (beforeMeta.has("viewDelivery") || beforeMeta.has("voiceUi"));
            if (!enrichTurnPayload(payload, clientId, uiViews, timeZoneId, localDay, locationFix, sensitive, foregroundView, askBeforeActing, phoneStatus, notesFolders)) {
                return new EnrichedTurnBody(body, null);
            }
            JSONObject afterMeta = payload.optJSONObject("metadata");
            String boundClientId = !hadViewDelivery && afterMeta != null && clientId != null
                && clientId.equals(afterMeta.optString("viewClientId", "")) ? clientId : null;
            return new EnrichedTurnBody(payload.toString().getBytes(StandardCharsets.UTF_8), boundClientId);
        } catch (JSONException notJson) {
            return new EnrichedTurnBody(body, null);
        }
    }

    private static JSONObject extractTurnMetadata(byte[] body) {
        if (body == null || body.length == 0) return null;
        try {
            JSONObject payload = new JSONObject(new String(body, StandardCharsets.UTF_8));
            return payload.optJSONObject("metadata");
        } catch (JSONException notJson) {
            return null;
        }
    }

    private static String extractTurnText(byte[] body) {
        if (body == null || body.length == 0) return null;
        try {
            JSONObject payload = new JSONObject(new String(body, StandardCharsets.UTF_8));
            return payload.opt("text") instanceof String text ? text : null;
        } catch (JSONException notJson) {
            return null;
        }
    }

    private static String resolveCurrentForegroundView(
        Context appContext,
        JSONObject metadata,
        AlphaSuitePolicy policy
    ) {
        String activeContextJson = null;
        String registeredView = null;
        String registeredPackage = null;
        String appBarPackage = null;
        try {
            activeContextJson = AlphaContextRegistryService.currentActiveContextJson();
            registeredView = AlphaContextRegistryService.currentForegroundRegisteredView();
            registeredPackage = AlphaContextRegistryService.currentForegroundRegisteredPackage();
            appBarPackage = AlphaContextRegistryService.currentForegroundAppBarOwnerPackage();
        } catch (RuntimeException ignored) {
        }
        String a11yPackage = null;
        try {
            AlphaAccessibilityService a11y = AlphaAccessibilityService.live();
            if (a11y != null) {
                a11yPackage = a11y.currentForegroundPackage();
            }
        } catch (RuntimeException ignored) {
        }
        String recentCallerPackage = null;
        try {
            recentCallerPackage = AlphaAgentBrokerService.currentRecentNativeCallerPackage();
        } catch (RuntimeException ignored) {
        }
        String defaultHomePackage = resolveDefaultHomePackage(appContext);
        return resolveForegroundObservationView(
            metadata,
            activeContextJson,
            a11yPackage,
            policy,
            defaultHomePackage,
            registeredView,
            registeredPackage,
            appBarPackage,
            recentCallerPackage,
            currentLastLaunchedView()
        );
    }

    static void recordLaunchedView(String viewId, ViewOrigin origin) {
        String normalized = normalizeObservationView(viewId);
        if (normalized == null || OBSERVATION_VIEW_HOME.equals(normalized) || "back".equals(normalized)) {
            clearLastLaunchedView();
            return;
        }
        lastLaunchedView = new RecentView(normalized, System.nanoTime(),
            origin == null ? null : new ViewOrigin(origin.channel(), origin.epoch()));
    }

    static void clearLastLaunchedView() {
        lastLaunchedView = null;
    }

    static String currentLastLaunchedView() {
        RecentView view = lastLaunchedView;
        if (view == null || (view.origin() != null && !view.origin().current())) return null;
        long elapsed = System.nanoTime() - view.atNanos();
        return elapsed >= 0 && elapsed <= TimeUnit.MILLISECONDS.toNanos(LAST_LAUNCHED_VIEW_WINDOW_MS) ? view.id() : null;
    }

    static String resolveForegroundObservationView(
        JSONObject metadata,
        String activeContextJson,
        String accessibilityForegroundPackage,
        AlphaSuitePolicy policy,
        String defaultHomePackage
    ) {
        return resolveForegroundObservationView(
            metadata,
            activeContextJson,
            accessibilityForegroundPackage,
            policy,
            defaultHomePackage,
            null,
            null,
            null,
            null,
            null
        );
    }

    static String resolveForegroundObservationView(
        JSONObject metadata,
        String activeContextJson,
        String accessibilityForegroundPackage,
        AlphaSuitePolicy policy,
        String defaultHomePackage,
        String registeredView,
        String registeredPackage,
        String appBarPackage,
        String recentBrokerCallerPackage,
        String recentLaunchedView
    ) {
        String overlayPackage = null;
        if (metadata != null) {
            JSONObject overlayContext = metadata.optJSONObject("overlayContext");
            if (overlayContext != null) {
                overlayPackage = foregroundPackageOrNull(overlayContext.optString("packageName", ""), defaultHomePackage);
            }
        }
        String a11yPackage = foregroundPackageOrNull(accessibilityForegroundPackage, defaultHomePackage);

        String ctxPackage = null;
        String ctxView = null;
        if (activeContextJson != null && !activeContextJson.isBlank()) {
            try {
                JSONObject root = new JSONObject(activeContextJson);
                ctxPackage = nonOverlayPackageOrNull(root.optString("packageName", ""));
                ctxView = normalizeObservationView(root.optString("view", ""));
            } catch (JSONException ignored) {
            }
        }

        String livePackage = overlayPackage != null ? overlayPackage : a11yPackage;
        if (livePackage != null) {
            if (ctxPackage != null && livePackage.equals(ctxPackage) && ctxView != null) {
                return ctxView;
            }
            String mapped = resolveCanonicalViewForPackage(livePackage, policy, defaultHomePackage);
            return mapped != null ? mapped : OBSERVATION_VIEW_EXTERNAL;
        }

        if (ctxView != null) {
            return ctxView;
        }
        if (ctxPackage != null) {
            String mapped = resolveCanonicalViewForPackage(ctxPackage, policy, defaultHomePackage);
            if (mapped != null) {
                return mapped;
            }
        }
        String normalizedRegistered = normalizeObservationView(registeredView);
        if (normalizedRegistered != null && !OBSERVATION_VIEW_HOME.equals(normalizedRegistered)) {
            return normalizedRegistered;
        }
        String[] fallbackPackages = new String[] { registeredPackage, appBarPackage, recentBrokerCallerPackage };
        for (String candidatePkg : fallbackPackages) {
            String cleanPkg = nonOverlayPackageOrNull(candidatePkg);
            if (cleanPkg != null) {
                String mapped = resolveCanonicalViewForPackage(cleanPkg, policy, defaultHomePackage);
                if (mapped != null && !OBSERVATION_VIEW_HOME.equals(mapped)) {
                    return mapped;
                }
            }
        }
        String launched = normalizeObservationView(recentLaunchedView);
        if (launched != null && !OBSERVATION_VIEW_HOME.equals(launched)) {
            return launched;
        }
        return OBSERVATION_VIEW_HOME;
    }

    static String resolveCanonicalViewForPackage(
        String packageName,
        AlphaSuitePolicy policy,
        String defaultHomePackage
    ) {
        if (isLauncherPackage(packageName, defaultHomePackage)) {
            return OBSERVATION_VIEW_HOME;
        }
        String pkg = nonOverlayPackageOrNull(packageName);
        if (pkg == null) return null;
        String direct = PACKAGE_TO_OBSERVATION_VIEW.get(pkg);
        if (direct != null) {
            return direct;
        }
        if (policy != null) {
            AlphaSuitePolicy.AppRule rule = policy.ruleForPackage(pkg);
            if (rule != null) {
                String fromView = normalizeObservationView(rule.view());
                if (fromView != null) {
                    return fromView;
                }
                String id = rule.id();
                if (id != null && !id.isBlank()) {
                    String stripped = id.startsWith("native_") ? id.substring("native_".length()) : id;
                    String fromId = normalizeObservationView(stripped);
                    if (fromId != null) {
                        return fromId;
                    }
                }
            }
        }
        return OBSERVATION_VIEW_EXTERNAL;
    }

    private static boolean isLauncherPackage(String packageName, String defaultHomePackage) {
        if (packageName == null || packageName.isBlank()) return false;
        String pkg = packageName.trim();
        if (defaultHomePackage != null && !defaultHomePackage.isBlank() && pkg.equals(defaultHomePackage.trim())) {
            return true;
        }
        return KNOWN_LAUNCHER_PACKAGES.contains(pkg);
    }

    private static String foregroundPackageOrNull(String packageName, String defaultHomePackage) {
        return isLauncherPackage(packageName, defaultHomePackage)
            ? packageName.trim()
            : nonOverlayPackageOrNull(packageName);
    }

    private static String nonOverlayPackageOrNull(String packageName) {
        if (packageName == null) return null;
        String trimmed = packageName.trim();
        if (trimmed.isEmpty() || OVERLAY_OR_SYSTEM_UI_PACKAGES.contains(trimmed)) {
            return null;
        }
        return trimmed;
    }

    static String normalizeObservationView(String rawView) {
        if (rawView == null || rawView.isBlank()) return null;
        String trimmed = rawView.trim().toLowerCase(Locale.ROOT);
        ViewTarget resolved = resolveViewRoute(trimmed);
        if (resolved != null && OBSERVATION_VIEW_PATTERN.matcher(resolved.canonicalViewId()).matches()) {
            return resolved.canonicalViewId();
        }
        String normalized = trimmed.replace('_', '-');
        return OBSERVATION_VIEW_PATTERN.matcher(normalized).matches() ? normalized : null;
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    public static boolean isAvailabilitySurface(Context context, String packageName, String activityName) {
        if (packageName == null || packageName.isBlank()) return false;
        try {
            var calendar = AlphaSuitePolicyLoader.load(context).ruleForId("native_calendar");
            if (calendar != null && packageName.equals(calendar.applicationId())) {
                return AlphaIpcContract.hasCoreSignature(context, packageName);
            }
            return activityName != null && !activityName.isBlank() && packageName.equals(resolveDefaultHomePackage(context, activityName));
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static String resolveDefaultHomePackage(Context appContext) {
        return resolveDefaultHomePackage(appContext, null);
    }

    private static String resolveDefaultHomePackage(Context appContext, String activity) {
        if (appContext == null) return null;
        try {
            PackageManager pm = appContext.getPackageManager();
            if (pm == null) return null;
            Intent homeIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            ResolveInfo info = pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY);
            if (info == null || info.activityInfo == null || info.activityInfo.packageName == null) {
                return null;
            }
            if (activity != null && !activity.equals(info.activityInfo.name) && !activity.equals(info.activityInfo.targetActivity)) return null;
            String pkg = info.activityInfo.packageName.trim();
            return pkg.isEmpty() || "android".equals(pkg) ? null : pkg;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** Extracts the bound view client ID from an outgoing conversation turn body, if present. */
    public static String extractBoundClientId(byte[] body) {
        if (body == null || body.length == 0) return null;
        try {
            JSONObject payload = new JSONObject(new String(body, StandardCharsets.UTF_8));
            JSONObject meta = payload.optJSONObject("metadata");
            if (meta == null) return null;
            String direct = meta.optString("viewClientId", "").trim();
            if (!direct.isEmpty() && CLIENT_ID_PATTERN.matcher(direct).matches()) {
                return direct;
            }
            JSONObject voiceUi = meta.optJSONObject("voiceUi");
            if (voiceUi != null) {
                String nested = voiceUi.optString("uiClientId", "").trim();
                if (!nested.isEmpty() && CLIENT_ID_PATTERN.matcher(nested).matches()) {
                    return nested;
                }
            }
            return null;
        } catch (JSONException notJson) {
            return null;
        }
    }

    /** Validates and normalizes an {@code http://} or {@code https://} URL for {@code BROWSER_OPEN}, rejecting all other schemes and credentials. */
    public static String sanitizeBrowserOpenUrl(String rawUrl) {
        if (rawUrl == null) return null;
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty() || trimmed.length() > 4096) return null;
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch <= 0x20 || ch == 0x7F) return null;
        }
        try {
            URI uri = new URI(trimmed);
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                return null;
            }
            String host = uri.getHost();
            String authority = uri.getRawAuthority();
            if (host == null || host.isBlank() || authority == null || authority.isBlank()) {
                return null;
            }
            if (uri.getRawUserInfo() != null || authority.indexOf('@') >= 0) {
                return null;
            }
            return trimmed;
        } catch (Exception malformed) {
            return null;
        }
    }

    /** Extracts the final prepared {@code BROWSER_OPEN} handoff matching {@code expectedClientId}, if any. */
    public static PreparedBrowserOpen extractPreparedBrowserOpen(JSONArray actionResults, String expectedClientId) {
        return extractPreparedBrowserOpen(actionResults, expectedClientId, "");
    }

    /** Extracts the final prepared {@code BROWSER_OPEN} handoff scoped to {@code turnKey} so new turns may reopen the same URL. */
    public static PreparedBrowserOpen extractPreparedBrowserOpen(
        JSONArray actionResults,
        String expectedClientId,
        String turnKey
    ) {
        if (actionResults == null || expectedClientId == null || expectedClientId.isBlank()) return null;
        String safeTurnKey = turnKey == null ? "" : turnKey.trim();
        PreparedBrowserOpen matched = null;
        for (int index = 0; index < actionResults.length(); index++) {
            JSONObject entry = actionResults.optJSONObject(index);
            if (entry == null || !"BROWSER_OPEN".equals(entry.optString("action", ""))) continue;
            JSONObject data = entry.optJSONObject("data");
            if (data == null) continue;
            JSONObject scope = data;
            if (!"BROWSER_OPEN".equals(scope.optString("actionName", ""))) {
                JSONObject values = data.optJSONObject("values");
                if (values == null || !"BROWSER_OPEN".equals(values.optString("actionName", ""))) {
                    continue;
                }
                scope = values;
            }
            if (!"open".equals(scope.optString("mode", ""))) continue;
            String clientId = scope.optString("clientId", "").trim();
            if (!expectedClientId.equals(clientId)) continue;
            JSONObject operation = scope.optJSONObject("operation");
            if (operation == null || !"browser_navigate".equals(operation.optString("type", ""))) continue;
            String safeUrl = sanitizeBrowserOpenUrl(operation.optString("url", ""));
            if (safeUrl == null) continue;
            boolean atOnce = Boolean.TRUE.equals(scope.opt("atOnce"));
            String requestId = scope.optString("requestId", entry.optString("id", "")).trim();
            String scopeToken = !requestId.isEmpty() ? requestId : safeTurnKey;
            String requestKey = clientId + "|" + (scopeToken.isEmpty() ? safeUrl : scopeToken + "|" + safeUrl)
                + "|" + (atOnce ? "1" : "0");
            matched = new PreparedBrowserOpen(safeUrl, atOnce, clientId, requestKey);
        }
        return matched;
    }

    /** Extracts a per-turn identifier ({@code messageId} or {@code userMessageId}) from an agent reply or SSE event. */
    public static String extractTurnKey(JSONObject event, String fallbackScope) {
        if (event != null) {
            String messageId = event.optString("messageId", "").trim();
            if (!messageId.isEmpty()) return messageId;
            String userMessageId = event.optString("userMessageId", "").trim();
            if (!userMessageId.isEmpty()) return userMessageId;
        }
        return fallbackScope == null ? "" : fallbackScope.trim();
    }

    /** Extracts the final prepared {@code MAPS_NAVIGATION_START} or {@code MAPS_SELECT} handoff, if any. */
    public static PreparedMapsHandoff extractPreparedMapsHandoff(
        JSONArray actionResults,
        String expectedClientId
    ) {
        return extractPreparedMapsHandoff(actionResults, expectedClientId, "");
    }

    /** Extracts the final prepared {@code MAPS_NAVIGATION_START} or {@code MAPS_SELECT} handoff scoped to {@code turnKey}. */
    public static PreparedMapsHandoff extractPreparedMapsHandoff(
        JSONArray actionResults,
        String expectedClientId,
        String turnKey
    ) {
        if (actionResults == null || expectedClientId == null || expectedClientId.isBlank()) return null;
        String safeTurnKey = turnKey == null ? "" : turnKey.trim();
        PreparedMapsHandoff matched = null;
        for (int index = 0; index < actionResults.length(); index++) {
            JSONObject entry = actionResults.optJSONObject(index);
            if (entry == null) continue;
            String action = entry.optString("action", "").trim();
            boolean isNavigate = "MAPS_NAVIGATION_START".equals(action);
            boolean isSelect = "MAPS_SELECT".equals(action);
            if (!isNavigate && !isSelect) continue;
            JSONObject data = entry.optJSONObject("data");
            if (data == null) continue;
            JSONObject scope = data;
            if (!scope.has("destination") && !scope.has("place") && !scope.has("state") && !scope.has("status")) {
                JSONObject values = data.optJSONObject("values");
                if (values != null) {
                    scope = values;
                }
            }
            if (!scope.optString("status", "").trim().isEmpty()) {
                continue;
            }
            if (isNavigate && scope.has("state") && !"handoff".equalsIgnoreCase(scope.optString("state", "").trim())) {
                continue;
            }
            JSONObject placeObj = isNavigate ? scope.optJSONObject("destination") : scope.optJSONObject("place");
            if (placeObj == null) {
                placeObj = isNavigate ? scope.optJSONObject("place") : scope.optJSONObject("destination");
            }
            if (placeObj == null) continue;
            String name = blankToNull(placeObj.optString("name", ""));
            String address = blankToNull(placeObj.optString("formattedAddress", placeObj.optString("address", "")));
            String providerPlaceId = blankToNull(placeObj.optString("providerPlaceId", placeObj.optString("placeId", "")));
            String provider = providerPlaceId == null ? null : blankToNull(placeObj.optString(
                "providerId",
                placeObj.optString("provider", scope.optString("providerId", scope.optString("provider", "")))
            ));
            Double lat = extractCoordinate(placeObj, true);
            Double lng = extractCoordinate(placeObj, false);
            if (lat == null || lng == null || lat < -90.0 || lat > 90.0 || lng < -180.0 || lng > 180.0) {
                lat = null;
                lng = null;
            }
            if (lat == null && name == null && address == null) continue;
            String travelMode = isNavigate
                ? normalizeTravelMode(scope.optString("travelMode", scope.optString("mode", "drive")))
                : null;
            PreparedMapsHandoff provisional = new PreparedMapsHandoff(
                action,
                isNavigate,
                name,
                address,
                providerPlaceId,
                lat,
                lng,
                travelMode,
                false,
                "",
                provider
            );
            String deepUri = provisional.buildAlphaUri();
            if (deepUri.isEmpty()) continue;
            String entryId = scope.optString("requestId", entry.optString("id", "")).trim();
            String scopeToken = !entryId.isEmpty()
                ? entryId
                : (!safeTurnKey.isEmpty() ? safeTurnKey : "epoch-" + currentTurnEpoch(expectedClientId));
            String requestKey = VIEW_TYPE_MAPS_HANDOFF + "|" + expectedClientId + "|" + scopeToken + "|" + deepUri;
            matched = new PreparedMapsHandoff(
                action,
                isNavigate,
                name,
                address,
                providerPlaceId,
                lat,
                lng,
                travelMode,
                false,
                requestKey,
                provider
            );
        }
        return matched;
    }

    private static boolean asksForNearbyPlaces(JSONObject scope, JSONObject card) {
        return card != null && "awaiting-location".equals(scope.opt("state"))
            && "locate".equals(card.opt("kind")) && PLACE_NEAR.equals(card.opt("intent"));
    }

    /** Extracts a {@code MAPS_PLACE} search query handoff to pair with an explicit {@code VIEWS("maps")} open. */
    static PreparedMapsHandoff extractPreparedMapsPlaceSearch(
        JSONArray actionResults,
        String expectedClientId,
        String turnKey
    ) {
        if (actionResults == null || expectedClientId == null || expectedClientId.isBlank()) return null;
        String safeTurnKey = turnKey == null ? "" : turnKey.trim();
        PreparedMapsHandoff matched = null;
        for (int index = 0; index < actionResults.length(); index++) {
            JSONObject entry = actionResults.optJSONObject(index);
            if (entry == null || !"MAPS_PLACE".equals(entry.optString("action", "").trim())) continue;
            JSONObject data = entry.optJSONObject("data");
            if (data == null) continue;
            JSONObject scope = data;
            if (!scope.has("query") && !scope.has("place") && !scope.has("places") && !scope.has("card")) {
                JSONObject values = data.optJSONObject("values");
                if (values != null) scope = values;
            }
            JSONObject card = scope.optJSONObject("card");
            boolean nearPhone = asksForNearbyPlaces(scope, card);
            String query = blankToNull(scope.optString("query", ""));
            if (card != null && (query == null || nearPhone)) {
                String cardQuery = blankToNull(card.optString("query", ""));
                if (cardQuery != null) query = cardQuery;
            }
            if (nearPhone && query == null) continue;
            Double lat = null;
            Double lng = null;
            if (card != null && "places".equals(card.optString("kind")) && !card.isNull("near")) {
                JSONObject near = card.optJSONObject("near");
                if (near == null) continue;
                if (hasCoordinateKeys(near)) {
                    lat = extractCoordinate(near, true);
                    lng = extractCoordinate(near, false);
                    if (lat == null || lng == null || Math.abs(lat) > 90 || Math.abs(lng) > 180) {
                        continue;
                    }
                }
            }
            if (query == null) {
                JSONObject placeObj = scope.optJSONObject("place");
                if (placeObj != null) query = blankToNull(placeObj.optString("name", ""));
            }
            if (query == null) {
                JSONArray places = scope.optJSONArray("places");
                if (places != null && places.length() > 0) {
                    JSONObject first = places.optJSONObject(0);
                    if (first != null) query = blankToNull(first.optString("name", ""));
                }
            }
            if (query == null) continue;
            PreparedMapsHandoff provisional = new PreparedMapsHandoff(
                "MAPS_PLACE", false, query, null, null, lat, lng, null, nearPhone, ""
            );
            String deepUri = provisional.buildAlphaUri();
            if (deepUri.isEmpty()) continue;
            String entryId = scope.optString("requestId", entry.optString("id", "")).trim();
            String scopeToken = !entryId.isEmpty()
                ? entryId
                : (!safeTurnKey.isEmpty() ? safeTurnKey : "epoch-" + currentTurnEpoch(expectedClientId));
            String requestKey = VIEW_TYPE_MAPS_HANDOFF + "|" + expectedClientId + "|" + scopeToken + "|" + deepUri;
            matched = new PreparedMapsHandoff(
                "MAPS_PLACE", false, query, null, null, lat, lng, null, nearPhone, requestKey
            );
        }
        return matched;
    }

    /** Extracts a direct native Maps search handoff when {@code MAPS_PLACE} returns an {@code awaiting-location} locate card. */
    static PreparedMapsHandoff extractPreparedMapsLocateHandoff(
        JSONArray actionResults,
        String expectedClientId,
        String turnKey
    ) {
        if (actionResults == null || expectedClientId == null || expectedClientId.isBlank()) return null;
        String safeTurnKey = turnKey == null ? "" : turnKey.trim();
        PreparedMapsHandoff matched = null;
        for (int index = 0; index < actionResults.length(); index++) {
            JSONObject entry = actionResults.optJSONObject(index);
            if (entry == null || !"MAPS_PLACE".equals(entry.optString("action", "").trim())) continue;
            JSONObject data = entry.optJSONObject("data");
            if (data == null) continue;
            JSONObject scope = data;
            if (!scope.has("state") && !scope.has("card")) {
                JSONObject values = data.optJSONObject("values");
                if (values != null) scope = values;
            }
            if (!"awaiting-location".equals(scope.optString("state", "").trim())) continue;
            JSONObject cardObj = scope.optJSONObject("card");
            if (cardObj == null || !"locate".equals(cardObj.optString("kind", "").trim())) continue;
            boolean nearPhone = asksForNearbyPlaces(scope, cardObj);
            String query = blankToNull(cardObj.optString("query", ""));
            if (query == null) query = blankToNull(scope.optString("query", ""));
            if (query == null) continue;
            PreparedMapsHandoff provisional = new PreparedMapsHandoff(
                "MAPS_PLACE", false, query, null, null, null, null, null, nearPhone, ""
            );
            String deepUri = provisional.buildAlphaUri();
            if (deepUri.isEmpty()) continue;
            String entryId = scope.optString("requestId", entry.optString("id", "")).trim();
            String scopeToken = !entryId.isEmpty()
                ? entryId
                : (!safeTurnKey.isEmpty() ? safeTurnKey : "epoch-" + currentTurnEpoch(expectedClientId));
            String requestKey = VIEW_TYPE_MAPS_HANDOFF + "|" + expectedClientId + "|" + scopeToken + "|" + deepUri;
            matched = new PreparedMapsHandoff(
                "MAPS_PLACE", false, query, null, null, null, null, null, nearPhone, requestKey
            );
        }
        return matched;
    }

    /** Extracts an unexecuted {@code BROWSER_BACK}, {@code BROWSER_FORWARD}, or {@code BROWSER_RELOAD} action handoff. */
    public static PreparedBrowserCommand extractPreparedBrowserCommand(
        JSONArray actionResults,
        String expectedClientId,
        String turnKey
    ) {
        if (actionResults == null || expectedClientId == null || expectedClientId.isBlank()) return null;
        String safeTurnKey = turnKey == null ? "" : turnKey.trim();
        PreparedBrowserCommand matched = null;
        for (int index = 0; index < actionResults.length(); index++) {
            JSONObject entry = actionResults.optJSONObject(index);
            if (entry == null) continue;
            String subaction = switch (entry.optString("action", "").trim()) {
                case "BROWSER_BACK" -> "back";
                case "BROWSER_FORWARD" -> "forward";
                case "BROWSER_RELOAD" -> "reload";
                default -> null;
            };
            if (subaction == null) continue;
            JSONObject data = entry.optJSONObject("data");
            if (data == null) continue;
            JSONObject scope = data;
            if (!scope.has("state") && !scope.has("mode") && !scope.has("dispatched") && !scope.has("ok")) {
                JSONObject values = data.optJSONObject("values");
                if (values != null) {
                    scope = values;
                }
            }
            JSONObject nestedData = scope.optJSONObject("data");
            if (scope.optBoolean("dispatched", false)
                || scope.optBoolean("completed", false)
                || scope.optBoolean("ok", false)
                || (nestedData != null && nestedData.optBoolean("dispatched", false))) {
                continue;
            }
            boolean isExplicitHandoff = "handoff".equalsIgnoreCase(scope.optString("state", "").trim())
                || subaction.equalsIgnoreCase(scope.optString("mode", "").trim());
            if (!isExplicitHandoff) continue;
            String clientId = scope.optString("clientId", "").trim();
            if (!clientId.isEmpty() && !expectedClientId.equals(clientId)) continue;
            String requestId = scope.optString("requestId", entry.optString("id", "")).trim();
            String scopeToken = !requestId.isEmpty()
                ? requestId
                : (!safeTurnKey.isEmpty() ? safeTurnKey : "epoch-" + currentTurnEpoch(expectedClientId));
            String requestKey = VIEW_TYPE_BROWSER_COMMAND + "|" + expectedClientId + "|" + scopeToken + "|" + subaction;
            matched = new PreparedBrowserCommand(
                requestKey,
                expectedClientId,
                "alpha",
                subaction,
                false,
                requestKey
            );
        }
        return matched;
    }

    /** Extracts a {@code view:interact} {@code browser-command} frame for {@code back}, {@code forward}, or {@code reload}. */
    public static PreparedBrowserCommand extractBrowserCommandInteract(
        JSONObject event,
        String expectedClientId
    ) {
        if (event == null || !"view:interact".equals(event.optString("type", "").trim())) return null;
        if (!"browser".equals(event.optString("viewId", "").trim())) return null;
        if (!"gui".equals(event.optString("viewType", "").trim())) return null;
        if (!CAPABILITY_BROWSER_COMMAND.equals(event.optString("capability", "").trim())) return null;
        String requestId = event.optString("requestId", "").trim();
        String installationId = event.optString("installationId", "").trim();
        String frameClientId = event.optString("clientId", "").trim();
        String resolvedClientId = !frameClientId.isEmpty()
            ? frameClientId
            : (expectedClientId == null ? "" : expectedClientId.trim());
        if (requestId.isEmpty() || installationId.isEmpty() || resolvedClientId.isEmpty()) return null;
        if (expectedClientId != null && !expectedClientId.isBlank() && !expectedClientId.equals(resolvedClientId)) {
            return null;
        }
        JSONObject params = event.optJSONObject("params");
        if (params == null) return null;
        JSONObject command = params.optJSONObject("command");
        String rawSubaction = command != null
            ? command.optString("subaction", "")
            : params.optString("subaction", params.optString("action", ""));
        String subaction = normalizeBrowserSubaction(rawSubaction);
        if (subaction == null) return null;
        return new PreparedBrowserCommand(
            requestId,
            resolvedClientId,
            installationId,
            subaction,
            true,
            requestId
        );
    }

    /** Extracts the owner's current turn text from a JSON conversation turn body, stripping history preamble if present. */
    public static String extractTurnPrompt(byte[] body) {
        if (body == null || body.length == 0) return null;
        try {
            JSONObject payload = new JSONObject(new String(body, StandardCharsets.UTF_8));
            String text = payload.optString("text", "");
            if (text.isBlank()) return null;
            if (text.startsWith("Earlier in this chat:\n")) {
                int split = text.indexOf("\n\n");
                if (split < "Earlier in this chat:\n".length() || split != text.lastIndexOf("\n\n")) return null;
                String history = text.substring("Earlier in this chat:\n".length(), split);
                for (String line : history.split("\n")) {
                    if (!line.startsWith("User: ") && !line.startsWith("Alpha: ")) return null;
                }
                text = text.substring(split + 2);
            }
            String trimmed = text.trim();
            return trimmed.isEmpty() ? null : trimmed;
        } catch (JSONException notJson) {
            return null;
        }
    }

    /** Returns true only for an explicit single-line request to open Telegram Saved Messages. */
    static boolean isTelegramSavedMessagesOpenPrompt(String rawPrompt) {
        if (rawPrompt == null) return false;
        String trimmed = rawPrompt.trim();
        if (trimmed.isEmpty() || trimmed.length() > 160) return false;
        if (trimmed.indexOf('\n') >= 0 || trimmed.indexOf('\r') >= 0) return false;
        String stripped = TELEGRAM_SAVED_PROMPT_PREFIX.matcher(trimmed).replaceFirst("").trim();
        while (!stripped.isEmpty()) {
            char last = stripped.charAt(stripped.length() - 1);
            if (last == '.' || last == '!' || last == '?') {
                stripped = stripped.substring(0, stripped.length() - 1).trim();
            } else {
                break;
            }
        }
        return !stripped.isEmpty() && TELEGRAM_SAVED_OPEN_PROMPT.matcher(stripped).matches();
    }

    /** Extracts the final prepared {@code VIEWS} (or Maps / Browser command) handoff matching {@code expectedClientId}. */
    public static PreparedView extractPreparedView(JSONArray actionResults, String expectedClientId) {
        return extractPreparedView(actionResults, expectedClientId, "", null);
    }

    /** Extracts the final prepared {@code VIEWS} (or Maps / Browser command) handoff scoped to {@code turnKey}. */
    public static PreparedView extractPreparedView(
        JSONArray actionResults,
        String expectedClientId,
        String turnKey
    ) {
        return extractPreparedView(actionResults, expectedClientId, turnKey, null);
    }

    /** Extracts the final prepared {@code VIEWS} (or Maps / Browser command) handoff scoped to {@code turnKey} and prompt. */
    public static PreparedView extractPreparedView(
        JSONArray actionResults,
        String expectedClientId,
        String turnKey,
        String turnPrompt
    ) {
        if (actionResults == null || expectedClientId == null || expectedClientId.isBlank()) return null;
        PreparedView matched = null;
        for (int index = 0; index < actionResults.length(); index++) {
            JSONObject entry = actionResults.optJSONObject(index);
            if (entry == null) continue;
            boolean drive = "DRIVE_SHOW_DRIVE".equals(entry.optString("action"));
            if (!drive && !"VIEWS".equals(entry.optString("action"))) continue;
            JSONObject data = entry.optJSONObject("data");
            if (data == null) continue;
            JSONObject values = data.optJSONObject("values");
            if (values == null) continue;
            JSONObject binding = values.optJSONObject("navigationBinding");
            if (binding == null) continue;
            String requestId = binding.optString("requestId", "").trim();
            String clientId = binding.optString("clientId", "").trim();
            String viewId = binding.optString("viewId", "").trim();
            String viewType = binding.optString("viewType", "").trim();
            String installationId = binding.optString("installationId", "").trim();
            if (requestId.isEmpty() || !expectedClientId.equals(clientId) || viewId.isEmpty()
                || !"gui".equals(viewType) || installationId.isEmpty()) {
                continue;
            }
            String subview = values.optString("subview", "").trim();
            if ("maps".equals(viewId) && subview.startsWith(MAPS_HANDOFF_SUBVIEW_PREFIX)) subview = "";
            if (("telegram".equals(viewId) || "telegram-saved-messages".equals(viewId))
                && TELEGRAM_SAVED_SUBVIEW.equals(subview)) subview = "";
            if (drive && (!"drive".equals(viewId) || !"drive".equals(values.opt("viewId"))
                || !Boolean.TRUE.equals(values.opt("navigationPrepared")) || values.has("subview")
                || !requestId.equals(values.opt("completedActionHandoffId")))) continue;
            matched = new PreparedView(
                requestId,
                clientId,
                viewId,
                viewType,
                installationId,
                subview.isEmpty() ? null : subview
            );
        }
        PreparedMapsHandoff mapsHandoff = extractPreparedMapsHandoff(actionResults, expectedClientId, turnKey);
        if (matched != null) {
            if ("maps".equals(matched.viewId())) {
                PreparedMapsHandoff effectiveMaps = mapsHandoff != null
                    ? mapsHandoff
                    : extractPreparedMapsPlaceSearch(actionResults, expectedClientId, turnKey);
                if (effectiveMaps != null) {
                    String serialized = effectiveMaps.serialize();
                    if (!serialized.isEmpty()) {
                        return new PreparedView(
                            matched.requestId(),
                            matched.clientId(),
                            matched.viewId(),
                            matched.viewType(),
                            matched.installationId(),
                            MAPS_HANDOFF_SUBVIEW_PREFIX + serialized
                        );
                    }
                }
            }
            if ("telegram-saved-messages".equals(matched.viewId())
                || ("telegram".equals(matched.viewId())
                    && (matched.subview() == null || matched.subview().isEmpty())
                    && isTelegramSavedMessagesOpenPrompt(turnPrompt))) {
                return new PreparedView(
                    matched.requestId(),
                    matched.clientId(),
                    matched.viewId(),
                    matched.viewType(),
                    matched.installationId(),
                    TELEGRAM_SAVED_SUBVIEW
                );
            }
            return matched;
        }
        if (mapsHandoff != null) {
            String serialized = mapsHandoff.serialize();
            if (!serialized.isEmpty()) {
                return new PreparedView(
                    mapsHandoff.requestKey(),
                    expectedClientId,
                    "maps",
                    VIEW_TYPE_MAPS_HANDOFF,
                    "alpha",
                    serialized
                );
            }
        }
        PreparedMapsHandoff locateHandoff = extractPreparedMapsLocateHandoff(actionResults, expectedClientId, turnKey);
        if (locateHandoff != null) {
            String serialized = locateHandoff.serialize();
            if (!serialized.isEmpty()) {
                return new PreparedView(
                    locateHandoff.requestKey(),
                    expectedClientId,
                    "maps",
                    VIEW_TYPE_MAPS_HANDOFF,
                    "alpha",
                    serialized
                );
            }
        }
        PreparedBrowserCommand browserCommand = extractPreparedBrowserCommand(actionResults, expectedClientId, turnKey);
        if (browserCommand != null) {
            return new PreparedView(
                browserCommand.requestKey(),
                expectedClientId,
                "browser",
                VIEW_TYPE_BROWSER_COMMAND,
                "alpha",
                browserCommand.subaction()
            );
        }
        return null;
    }

    /** Dispatches a prepared {@code VIEWS}, Maps, or Browser command handoff asynchronously on the Headless Core worker. */
    public static void dispatchPreparedAsync(Context context, ViewOrigin origin, PreparedView prepared) {
        if (context == null || prepared == null) return;
        boolean directHandoff = prepared.isMapsHandoff() || prepared.isBrowserCommand();
        if (origin == null || !origin.current()) return;
        LaunchExecutor executor = createAndroidExecutor(context, origin);
        if (!executor.mayLaunch()) return;
        if (directHandoff) {
            if (!handoffDedupAllow(prepared.requestId())) return;
        } else {
            if (!claimDedupAllow(prepared.requestId())) return;
        }
        Context appContext = context.getApplicationContext();
        VIEW_EXECUTOR.execute(() -> {
            AlphaSuitePolicy policy = AlphaSuitePolicyLoader.load(appContext);
            executePreparedView(prepared, policy, executor, origin);
        });
    }

    /** Dispatches a prepared {@code MAPS_NAVIGATION_START} or {@code MAPS_SELECT} handoff asynchronously. */
    private static void dispatchMapsHandoffAsync(Context context, ViewOrigin origin, PreparedMapsHandoff prepared) {
        if (context == null || prepared == null) return;
        LaunchExecutor executor = createAndroidExecutor(context, origin);
        if (!executor.mayLaunch() || prepared.buildAlphaUri().isEmpty()) return;
        if (!handoffDedupAllow(prepared.requestKey())) return;
        Context appContext = context.getApplicationContext();
        VIEW_EXECUTOR.execute(() -> {
            AlphaSuitePolicy policy = AlphaSuitePolicyLoader.load(appContext);
            executeMapsHandoff(prepared, policy, executor);
        });
    }

    /** Executes a prepared {@code MAPS_NAVIGATION_START} or {@code MAPS_SELECT} handoff synchronously. */
    public static boolean executeMapsHandoff(
        PreparedMapsHandoff prepared,
        AlphaSuitePolicy policy,
        LaunchExecutor executor
    ) {
        return launchMapsHandoff(policy, executor, prepared, null);
    }

    /** Executes one native Maps operation ({@code reroute}, {@code stop}, {@code start}, or {@code select}) with structured receipt parsing. */
    public static MapsNavigationOutcome executeMapsNavigationOperation(
        JSONObject operation,
        AlphaSuitePolicy policy,
        LaunchExecutor executor
    ) {
        if (operation == null || policy == null || executor == null) {
            return MapsNavigationOutcome.fail("MAPS_INVALID_INPUT", "Invalid Maps navigation request.");
        }
        String kind = operation.optString("kind", "").trim();
        try {
            return switch (kind) {
                case "reroute" -> executeMapsControlOperation(
                    policy,
                    executor,
                    AlphaIpcContract.SCHEME_ALPHA + "://maps/reroute",
                    new JSONObject().put("view", "Maps").put("action", "reroute").toString(),
                    "navigating",
                    "No guidance is running to reroute.",
                    "Maps could not reroute right now."
                );
                case "stop" -> executeMapsControlOperation(
                    policy,
                    executor,
                    AlphaIpcContract.SCHEME_ALPHA + "://maps/stop",
                    new JSONObject().put("view", "Maps").put("action", "stop").toString(),
                    "stopped",
                    "No guidance is running to stop.",
                    "Maps could not stop navigation right now."
                );
                case "start" -> {
                    JSONObject req = operation.optJSONObject("request");
                    JSONObject dest = req == null ? null : req.optJSONObject("destination");
                    if (req == null || dest == null) {
                        yield MapsNavigationOutcome.fail("MAPS_INVALID_INPUT", "Missing destination for Maps navigation.");
                    }
                    String travelMode = normalizeTravelMode(req.optString("travelMode", "drive"));
                    PreparedMapsHandoff handoff = buildMapsHandoffFromPlace("MAPS_NAVIGATION_START", true, dest, travelMode);
                    if (handoff == null) {
                        yield MapsNavigationOutcome.fail("MAPS_INVALID_INPUT", "Invalid destination for Maps navigation.");
                    }
                    ActionOpenReceipt receipt = launchMapsWithReceipt(policy, executor, handoff.buildAlphaUri(), handoff.toPayloadJson());
                    if (receipt == null) {
                        yield MapsNavigationOutcome.fail("MAPS_DEVICE_UNAVAILABLE", "Maps could not be shown on the phone right now.");
                    }
                    if (!receipt.switched()) {
                        yield MapsNavigationOutcome.fail(
                            "NotFound".equals(receipt.errorCode()) ? "MAPS_NOT_FOUND" : "MAPS_DEVICE_UNAVAILABLE",
                            "Maps could not start navigation right now."
                        );
                    }
                    String navState = parseAllowedNavState(
                        receipt.resultJson(),
                        Set.of("navigating", "awaiting-location", "awaiting-confirmation"),
                        "navigating"
                    );
                    JSONObject status = new JSONObject().put("state", navState).put("travelMode", travelMode);
                    String boundedName = boundReceiptText(handoff.name(), 300);
                    if (boundedName != null) status.put("placeName", boundedName);
                    yield MapsNavigationOutcome.ok(status);
                }
                case "select" -> {
                    JSONObject place = operation.optJSONObject("place");
                    if (place == null) {
                        yield MapsNavigationOutcome.fail("MAPS_INVALID_INPUT", "Missing place for Maps selection.");
                    }
                    PreparedMapsHandoff handoff = buildMapsHandoffFromPlace("MAPS_SELECT", false, place, null);
                    if (handoff == null) {
                        yield MapsNavigationOutcome.fail("MAPS_INVALID_INPUT", "Invalid place for Maps selection.");
                    }
                    ActionOpenReceipt receipt = launchMapsWithReceipt(policy, executor, handoff.buildAlphaUri(), handoff.toPayloadJson());
                    if (receipt == null) {
                        yield MapsNavigationOutcome.fail("MAPS_DEVICE_UNAVAILABLE", "Maps could not be shown on the phone right now.");
                    }
                    if (!receipt.switched()) {
                        yield MapsNavigationOutcome.fail("MAPS_DEVICE_UNAVAILABLE", "Maps could not show that place right now.");
                    }
                    JSONObject status = new JSONObject().put("state", "selected");
                    String boundedName = boundReceiptText(handoff.name(), 300);
                    if (boundedName != null) status.put("placeName", boundedName);
                    yield MapsNavigationOutcome.ok(status);
                }
                default -> MapsNavigationOutcome.fail("MAPS_INVALID_INPUT", "Unsupported Maps navigation operation.");
            };
        } catch (JSONException invalid) {
            return MapsNavigationOutcome.fail("MAPS_INVALID_INPUT", "Invalid Maps navigation response.");
        }
    }

    private static MapsNavigationOutcome executeMapsControlOperation(
        AlphaSuitePolicy policy,
        LaunchExecutor executor,
        String deepUri,
        String payloadJson,
        String successState,
        String notNavigatingMessage,
        String unavailableMessage
    ) throws JSONException {
        ActionOpenReceipt receipt = launchMapsWithReceipt(policy, executor, deepUri, payloadJson);
        if (receipt == null) {
            return MapsNavigationOutcome.fail("MAPS_DEVICE_UNAVAILABLE", "Maps could not be shown on the phone right now.");
        }
        if (receipt.switched()) {
            return MapsNavigationOutcome.ok(new JSONObject().put("state", successState));
        }
        String err = receipt.errorCode() == null ? "" : receipt.errorCode().trim();
        if ("LocationUnavailable".equals(err) && "navigating".equals(successState)) {
            return MapsNavigationOutcome.ok(new JSONObject().put("state", "awaiting-location"));
        }
        if ("NotNavigating".equals(err)) {
            return MapsNavigationOutcome.fail("MAPS_DEVICE_UNAVAILABLE", notNavigatingMessage);
        }
        if ("NotFound".equals(err)) {
            return MapsNavigationOutcome.fail("MAPS_NOT_FOUND", "No alternate route could be found.");
        }
        return MapsNavigationOutcome.fail("MAPS_DEVICE_UNAVAILABLE", unavailableMessage);
    }

    private static PreparedMapsHandoff buildMapsHandoffFromPlace(
        String action,
        boolean startNavigation,
        JSONObject placeObj,
        String travelMode
    ) {
        if (placeObj == null) return null;
        String name = blankToNull(placeObj.optString("name", ""));
        String address = blankToNull(placeObj.optString("formattedAddress", placeObj.optString("address", "")));
        String providerPlaceId = blankToNull(placeObj.optString("providerPlaceId", placeObj.optString("placeId", "")));
        String provider = providerPlaceId == null ? null : blankToNull(placeObj.optString("providerId", placeObj.optString("provider", "")));
        Double lat = extractCoordinate(placeObj, true);
        Double lng = extractCoordinate(placeObj, false);
        if (lat == null || lng == null || lat < -90.0 || lat > 90.0 || lng < -180.0 || lng > 180.0) {
            lat = null;
            lng = null;
        }
        if (lat == null && name == null && address == null) return null;
        PreparedMapsHandoff handoff = new PreparedMapsHandoff(
            action,
            startNavigation,
            name,
            address,
            providerPlaceId,
            lat,
            lng,
            travelMode,
            false,
            "",
            provider
        );
        return handoff.buildAlphaUri().isEmpty() ? null : handoff;
    }

    private static ActionOpenReceipt launchMapsWithReceipt(
        AlphaSuitePolicy policy,
        LaunchExecutor executor,
        String deepUri,
        String payloadJson
    ) {
        if (policy == null || executor == null || deepUri == null || deepUri.isBlank()) return null;
        List<AlphaSuitePolicy.AppRule> candidates = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "maps");
        if (candidates.isEmpty()) return null;
        String claimId = "maps-op-" + UUID.randomUUID();
        for (AlphaSuitePolicy.AppRule rule : candidates) {
            String pkg = rule.applicationId();
            if (!executor.isSignedAlphaInstalled(pkg)) continue;
            CompletableFuture<ActionOpenReceipt> receiptFuture = new CompletableFuture<>();
            if (executor.launchAgentOpenWithReceipt(pkg, deepUri, claimId, payloadJson, receiptFuture::complete)) {
                executor.collapseOverlay();
                try {
                    ActionOpenReceipt receipt = receiptFuture.get(MAPS_ACTION_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    return receipt == null ? new ActionOpenReceipt(false, null, "Timeout") : receipt;
                } catch (Exception timedOut) {
                    return new ActionOpenReceipt(false, null, "Timeout");
                }
            }
        }
        return null;
    }

    private static String parseAllowedNavState(String resultJson, Set<String> allowed, String fallback) {
        if (resultJson != null && !resultJson.isBlank()) {
            try {
                String state = new JSONObject(resultJson).optString("state", "").trim();
                if (allowed.contains(state)) return state;
            } catch (JSONException ignored) {
            }
        }
        return fallback;
    }

    private static String boundReceiptText(String raw, int maxChars) {
        if (raw == null) return null;
        String cleaned = raw.replaceAll("[\\u0000-\\u001f\\u007f]", " ").trim();
        if (cleaned.isEmpty()) return null;
        return cleaned.length() <= maxChars ? cleaned : cleaned.substring(0, maxChars).trim();
    }

    /** Seam for deterministic JVM testing of back navigation and root-activity Home fallback. */
    interface BackNavigationProbe {
        String foregroundPackage();
        String foregroundActivity();
        String activeContextSnapshot();
        String windowSignature();
        boolean isLauncherPackage(String packageName);
        void prepareTransitionWatch();
        boolean dispatchBack();
        boolean awaitTransition(long timeoutMs);
        void finishTransitionWatch();
        boolean launchHome();
    }

    /** Executes Back and goes Home only when Back was a no-op: same non-Home package, activity, context, windows and node tree. */
    static boolean performBackWithRootFallback(BackNavigationProbe probe, long transitionWaitMs) {
        if (probe == null) return false;
        String beforePkg = normalizeBackToken(probe.foregroundPackage());
        String beforeAct = normalizeBackToken(probe.foregroundActivity());
        String beforeCtx = canonicalContextState(probe.activeContextSnapshot());
        String beforeWindows = normalizeBackToken(probe.windowSignature());
        probe.prepareTransitionWatch();
        try {
            boolean dispatched = probe.dispatchBack();
            if (!dispatched) {
                return probe.launchHome();
            }
            if (beforePkg.isEmpty() || beforeWindows.isEmpty() || probe.isLauncherPackage(beforePkg)) {
                return true;
            }
            probe.awaitTransition(Math.max(0L, transitionWaitMs));
            String afterPkg = normalizeBackToken(probe.foregroundPackage());
            String afterAct = normalizeBackToken(probe.foregroundActivity());
            String afterCtx = canonicalContextState(probe.activeContextSnapshot());
            boolean unchanged = beforePkg.equals(afterPkg)
                && beforeAct.equals(afterAct)
                && beforeCtx.equals(afterCtx)
                && beforeWindows.equals(normalizeBackToken(probe.windowSignature()));
            if (unchanged) {
                return probe.launchHome();
            }
            return true;
        } finally {
            probe.finishTransitionWatch();
        }
    }

    static String canonicalContextState(String activeContextJson) {
        if (activeContextJson == null || activeContextJson.isBlank()) return "";
        try {
            JSONObject root = new JSONObject(activeContextJson);
            root.remove("updatedAt");
            root.remove("expiresAt");
            return root.toString();
        } catch (JSONException invalid) {
            return activeContextJson.trim();
        }
    }

    private static String normalizeBackToken(String value) {
        return value == null ? "" : value.trim();
    }

    /** Opens a validated {@code alpha://maps/navigate} or {@code alpha://maps/place} handoff inside native Maps. */
    public static boolean launchMapsHandoff(
        AlphaSuitePolicy policy,
        LaunchExecutor executor,
        PreparedMapsHandoff prepared,
        String claimId
    ) {
        if (policy == null || executor == null || prepared == null || !executor.mayLaunch()) return false;
        String deepUri = prepared.buildAlphaUri();
        if (deepUri.isEmpty()) return false;
        List<AlphaSuitePolicy.AppRule> candidates = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "maps");
        if (candidates.isEmpty()) return false;
        String payloadJson = prepared.toPayloadJson();
        boolean awaitCallback = claimId != null && !claimId.isEmpty();
        for (AlphaSuitePolicy.AppRule rule : candidates) {
            String pkg = rule.applicationId();
            if (!executor.isSignedAlphaInstalled(pkg)) continue;
            CompletableFuture<Boolean> callbackResult = awaitCallback ? new CompletableFuture<>() : null;
            if (executor.launchAgentOpen(
                pkg,
                deepUri,
                claimId,
                payloadJson,
                callbackResult == null ? null : callbackResult::complete
            )) {
                if (!executor.isCurrent()) return false;
                executor.collapseOverlay();
                if (awaitCallback && !Boolean.TRUE.equals(confirmation(callbackResult, executor, ACTION_CALLBACK_TIMEOUT_MS))) return false;
                recordLaunchedView("maps", executor.origin());
                return true;
            }
        }
        return false;
    }

    private static Boolean confirmation(CompletableFuture<Boolean> pending, LaunchExecutor executor, long timeout) {
        try {
            Boolean accepted = pending.get(timeout, TimeUnit.MILLISECONDS);
            return executor.isCurrent() ? accepted : null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException unavailable) {
        }
        return null;
    }

    /** Dispatches {@code alpha://browser/back}, {@code /forward}, or {@code /reload} to signed native Alpha Browser. */
    public static boolean launchBrowserCommand(
        AlphaSuitePolicy policy,
        LaunchExecutor executor,
        String rawSubaction,
        String claimId
    ) {
        if (policy == null || executor == null) return false;
        String subaction = normalizeBrowserSubaction(rawSubaction);
        if (subaction == null) return false;
        List<AlphaSuitePolicy.AppRule> candidates = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "browser");
        if (candidates.isEmpty()) return false;
        String deepUri = AlphaIpcContract.SCHEME_ALPHA + "://browser/" + subaction;
        String payloadJson;
        try {
            payloadJson = new JSONObject().put("view", "Browser").put("action", subaction).toString();
        } catch (JSONException ignored) {
            payloadJson = "";
        }
        boolean awaitCallback = claimId != null && !claimId.isEmpty();
        for (AlphaSuitePolicy.AppRule rule : candidates) {
            String pkg = rule.applicationId();
            if (!executor.isSignedAlphaInstalled(pkg)) continue;
            CompletableFuture<Boolean> callbackResult = awaitCallback ? new CompletableFuture<>() : null;
            if (executor.launchAgentOpen(
                pkg,
                deepUri,
                claimId,
                payloadJson,
                callbackResult == null ? null : callbackResult::complete
            )) {
                if (!executor.isCurrent()) return false;
                executor.collapseOverlay();
                if (!awaitCallback) return true;
                return Boolean.TRUE.equals(confirmation(callbackResult, executor, ACTION_CALLBACK_TIMEOUT_MS));
            }
        }
        return false;
    }

    /** Executes a {@code view:interact} {@code browser-command} frame (claim -> native Browser -> interact-result). */
    public static boolean executeBrowserInteractFrame(
        PreparedBrowserCommand command,
        AlphaSuitePolicy policy,
        LaunchExecutor executor,
        AgentRpc rpc
    ) {
        if (command == null || !command.interactFrame() || policy == null || executor == null || rpc == null || !executor.isCurrent()) {
            return false;
        }
        String subaction = normalizeBrowserSubaction(command.subaction());
        if (subaction == null) return false;
        try {
            JSONObject claimReq = new JSONObject()
                .put("requestId", command.requestId())
                .put("clientId", command.clientId())
                .put("viewId", "browser")
                .put("viewType", "gui")
                .put("installationId", command.installationId());
            AgentChannel.Response claimResp = rpc.request(
                "POST",
                ROUTE_INTERACT_CLAIM,
                claimReq.toString().getBytes(StandardCharsets.UTF_8)
            ).get(AGENT_RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (claimResp == null || claimResp.status() != 200 || claimResp.body() == null) {
                return false;
            }
            JSONObject claimJson = new JSONObject(new String(claimResp.body(), StandardCharsets.UTF_8));
            String claimId = claimJson.optString("claimId", "").trim();
            if (claimId.isEmpty() || !executor.isCurrent()) return false;

            boolean dispatched = launchBrowserCommand(policy, executor, subaction, claimId);
            JSONObject resultReq = new JSONObject()
                .put("requestId", command.requestId())
                .put("clientId", command.clientId())
                .put("viewId", "browser")
                .put("viewType", "gui")
                .put("installationId", command.installationId())
                .put("claimId", claimId)
                .put("success", dispatched);
            if (dispatched) {
                resultReq.put("result", new JSONObject()
                    .put("ok", true)
                    .put("data", new JSONObject()
                        .put("dispatched", true)
                        .put("completed", false)
                        .put("requiresReadback", false)));
            } else {
                resultReq.put("error", "Browser could not run " + subaction + " right now.");
            }
            if (!executor.isCurrent()) return false;
            var settled = rpc.request(
                "POST",
                ROUTE_INTERACT_RESULT,
                resultReq.toString().getBytes(StandardCharsets.UTF_8)
            ).get(AGENT_RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            return dispatched && settled != null && settled.status() >= 200 && settled.status() < 300 && executor.isCurrent();
        } catch (Exception failed) {
            warnQuietly("Browser interact failed for " + subaction + ": " + failed.getMessage());
            return false;
        }
    }

    /** Handles an incoming {@code Topic.VIEW} {@code view:interact} frame asynchronously on the Headless Core worker. */
    public static boolean handleViewInteractEventAsync(
        Context context,
        ViewOrigin origin,
        String expectedClientId,
        JSONObject event
    ) {
        if (context == null || origin == null || event == null) return false;
        LaunchExecutor executor = createAndroidExecutor(context, origin);
        if (!executor.isCurrent()) return false;
        PreparedBrowserCommand command = extractBrowserCommandInteract(event, expectedClientId);
        if (command != null) {
            if (!claimDedupAllow(command.requestId())) return false;
            Context appContext = context.getApplicationContext();
            VIEW_EXECUTOR.execute(() -> {
                AlphaSuitePolicy policy = AlphaSuitePolicyLoader.load(appContext);
                executeBrowserInteractFrame(command, policy, executor, origin);
            });
            return true;
        }
        PreparedBrowserCommand unsupported = extractUnsupportedBrowserCommandInteract(event, expectedClientId);
        if (unsupported != null && claimDedupAllow(unsupported.requestId())) {
            VIEW_EXECUTOR.execute(() -> {
                if (executor.isCurrent()) failUnsupportedBrowserInteractFrame(unsupported, origin);
            });
            return true;
        }
        return false;
    }

    private static PreparedBrowserCommand extractUnsupportedBrowserCommandInteract(
        JSONObject event,
        String expectedClientId
    ) {
        if (event == null || !"view:interact".equals(event.optString("type", "").trim())) return null;
        if (!"browser".equals(event.optString("viewId", "").trim())) return null;
        if (!"gui".equals(event.optString("viewType", "").trim())) return null;
        if (!CAPABILITY_BROWSER_COMMAND.equals(event.optString("capability", "").trim())) return null;
        String requestId = event.optString("requestId", "").trim();
        String installationId = event.optString("installationId", "").trim();
        String frameClientId = event.optString("clientId", "").trim();
        String resolvedClientId = !frameClientId.isEmpty()
            ? frameClientId
            : (expectedClientId == null ? "" : expectedClientId.trim());
        if (requestId.isEmpty() || installationId.isEmpty() || resolvedClientId.isEmpty()) return null;
        if (expectedClientId != null && !expectedClientId.isBlank() && !expectedClientId.equals(resolvedClientId)) {
            return null;
        }
        JSONObject params = event.optJSONObject("params");
        JSONObject command = params == null ? null : params.optJSONObject("command");
        String rawSubaction = command != null
            ? command.optString("subaction", "")
            : (params == null ? "" : params.optString("subaction", params.optString("action", "")));
        if (normalizeBrowserSubaction(rawSubaction) != null) return null;
        String safeLabel = rawSubaction == null ? "" : rawSubaction.trim();
        return new PreparedBrowserCommand(requestId, resolvedClientId, installationId, safeLabel, true, requestId);
    }

    private static void failUnsupportedBrowserInteractFrame(PreparedBrowserCommand command, AgentRpc rpc) {
        try {
            JSONObject claimReq = new JSONObject()
                .put("requestId", command.requestId())
                .put("clientId", command.clientId())
                .put("viewId", "browser")
                .put("viewType", "gui")
                .put("installationId", command.installationId());
            AgentChannel.Response claimResp = rpc.request(
                "POST",
                ROUTE_INTERACT_CLAIM,
                claimReq.toString().getBytes(StandardCharsets.UTF_8)
            ).get(AGENT_RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (claimResp == null || claimResp.status() != 200 || claimResp.body() == null) return;
            JSONObject claimJson = new JSONObject(new String(claimResp.body(), StandardCharsets.UTF_8));
            String claimId = claimJson.optString("claimId", "").trim();
            if (claimId.isEmpty()) return;
            JSONObject resultReq = new JSONObject()
                .put("requestId", command.requestId())
                .put("clientId", command.clientId())
                .put("viewId", "browser")
                .put("viewType", "gui")
                .put("installationId", command.installationId())
                .put("claimId", claimId)
                .put("success", false)
                .put("error", "Unsupported browser command");
            rpc.request(
                "POST",
                ROUTE_INTERACT_RESULT,
                resultReq.toString().getBytes(StandardCharsets.UTF_8)
            ).get(AGENT_RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        }
    }

    /** Subscribes Headless Core to {@code Topic.VIEW} for {@code clientId} so live {@code view:interact} browser commands succeed. */
    public static void ensureViewInteractFeed(Context context, String clientId) {
        if (context == null || !BuildConfig.ALPHA_CORE_HEADLESS
            || clientId == null || !CLIENT_ID_PATTERN.matcher(clientId).matches()) {
            return;
        }
        AgentChannel channel;
        try {
            channel = AgentService.channel();
        } catch (Throwable unavailable) {
            return;
        }
        ensureViewInteractFeed(context, channel, clientId);
    }

    /** Subscribes {@code channel} to {@code Topic.VIEW} for {@code clientId} with bounded active subscription retention. */
    public static void ensureViewInteractFeed(Context context, AgentChannel channel, String clientId) {
        if (context == null || channel == null
            || clientId == null || !CLIENT_ID_PATTERN.matcher(clientId).matches()) {
            return;
        }
        ViewOrigin origin = new ViewOrigin(channel);
        if (!origin.current()) return;
        Context appContext = context.getApplicationContext();
        ViewFeed feed = new ViewFeed(origin, clientId);
        String subId = "hv-" + UUID.randomUUID();
        AgentChannel.Listener listener = new AgentChannel.Listener() {
            @Override public void head(String id, long index, int status, Map<String, String> headers) {}
            @Override public void chunk(String id, long index, byte[] data) {}

            @Override public void event(String id, long index, JSONObject event) {
                if (origin.current()) handleViewInteractEventAsync(appContext, origin, clientId, event);
            }

            @Override public void settled(String id, Outcome outcome, byte[] body) {
                synchronized (ACTIVE_VIEW_FEED_SUBSCRIPTIONS) {
                    ACTIVE_VIEW_FEED_SUBSCRIPTIONS.remove(feed, subId);
                }
            }
        };
        Map.Entry<ViewFeed, String> evicted = null;
        synchronized (ACTIVE_VIEW_FEED_SUBSCRIPTIONS) {
            if (ACTIVE_VIEW_FEED_SUBSCRIPTIONS.containsKey(feed)) return;
            synchronized (channel.policy()) {
                if (!origin.current()) return;
                try {
                    if (channel.subscribe(VIEW_FEED_OWNER, subId, Topic.VIEW, clientId, listener) != null) return;
                } catch (RuntimeException unavailable) {
                    return;
                }
            }
            if (ACTIVE_VIEW_FEED_SUBSCRIPTIONS.size() >= MAX_VIEW_FEED_SUBSCRIPTIONS) {
                var oldest = ACTIVE_VIEW_FEED_SUBSCRIPTIONS.entrySet().iterator();
                var entry = oldest.next();
                evicted = Map.entry(entry.getKey(), entry.getValue());
                oldest.remove();
            }
            ACTIVE_VIEW_FEED_SUBSCRIPTIONS.put(feed, subId);
        }
        if (evicted != null) {
            try {
                evicted.getKey().origin().channel().abort(VIEW_FEED_OWNER, evicted.getValue());
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** Dispatches a prepared {@code BROWSER_OPEN} handoff asynchronously, gating non-{@code atOnce} opens behind owner review. */
    public static void dispatchBrowserOpenAsync(
        Context context,
        ViewOrigin origin,
        PreparedBrowserOpen prepared,
        BrowserOpenReviewer reviewer
    ) {
        if (context == null || prepared == null) return;
        String safeUrl = sanitizeBrowserOpenUrl(prepared.url());
        if (safeUrl == null) return;
        if (!prepared.atOnce() && reviewer == null) return;
        LaunchExecutor executor = createAndroidExecutor(context, origin);
        if (!executor.mayLaunch() || !browserOpenDedupAllow(prepared.requestKey())) return;
        Context appContext = context.getApplicationContext();
        Runnable open = () -> {
            if (executor.mayLaunch()) launchBrowserUrl(AlphaSuitePolicyLoader.load(appContext), executor, safeUrl);
        };
        if (prepared.atOnce()) {
            VIEW_EXECUTOR.execute(open);
        } else {
            reviewer.review("Open this page?", safeUrl, "Open", "Cancel", approved -> {
                if (Boolean.TRUE.equals(approved)) VIEW_EXECUTOR.execute(open);
            });
        }
    }

    /** Executes a {@code BROWSER_OPEN} handoff synchronously (immediate when {@code atOnce}, else owner-reviewed). */
    public static boolean executeBrowserOpen(
        PreparedBrowserOpen prepared,
        AlphaSuitePolicy policy,
        LaunchExecutor executor,
        BrowserOpenReviewer reviewer
    ) {
        if (prepared == null || policy == null || executor == null) return false;
        String safeUrl = sanitizeBrowserOpenUrl(prepared.url());
        if (safeUrl == null) return false;
        if (prepared.atOnce()) {
            return launchBrowserUrl(policy, executor, safeUrl);
        }
        if (reviewer == null) {
            return false;
        }
        boolean[] opened = new boolean[] { false };
        reviewer.review("Open this page?", safeUrl, "Open", "Cancel", approved -> {
            if (Boolean.TRUE.equals(approved)) {
                opened[0] = launchBrowserUrl(policy, executor, safeUrl);
            }
        });
        return opened[0];
    }

    /** Opens a validated {@code http://} or {@code https://} URL inside the signed native Alpha Browser app. */
    public static boolean launchBrowserUrl(
        AlphaSuitePolicy policy,
        LaunchExecutor executor,
        String rawUrl
    ) {
        if (policy == null || executor == null || !executor.mayLaunch()) return false;
        String safeUrl = sanitizeBrowserOpenUrl(rawUrl);
        if (safeUrl == null) return false;
        List<AlphaSuitePolicy.AppRule> candidates = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "browser");
        if (candidates.isEmpty()) return false;
        String encodedUrl = URLEncoder.encode(safeUrl, StandardCharsets.UTF_8).replace("+", "%20");
        String deepUri = AlphaIpcContract.SCHEME_ALPHA + "://browser/open?url=" + encodedUrl;
        String payloadJson;
        try {
            payloadJson = new JSONObject().put("view", "Browser").put("url", safeUrl).toString();
        } catch (JSONException ignored) {
            payloadJson = "";
        }
        for (AlphaSuitePolicy.AppRule rule : candidates) {
            String pkg = rule.applicationId();
            if (!executor.isSignedAlphaInstalled(pkg)) continue;
            if (executor.launchAgentOpen(pkg, deepUri, null, payloadJson, null)) {
                if (!executor.isCurrent()) return false;
                recordLaunchedView("browser", executor.origin());
                executor.collapseOverlayForBrowserPage();
                return true;
            }
        }
        return false;
    }

    /** Dispatches any prepared {@code VIEWS} or {@code BROWSER_OPEN} handoff found inside an SSE event on a background thread. */
    public static void handleSseEventAsync(
        Context context,
        ViewOrigin origin,
        JSONObject event,
        String expectedClientId
    ) {
        handleSseEventAsync(context, origin, event, expectedClientId, null);
    }

    /** Dispatches any prepared {@code VIEWS}, Maps, or {@code BROWSER_OPEN} handoff found inside an SSE event on a background thread. */
    public static void handleSseEventAsync(
        Context context,
        ViewOrigin origin,
        JSONObject event,
        String expectedClientId,
        BrowserOpenReviewer reviewer
    ) {
        if (context == null || origin == null || event == null || expectedClientId == null || expectedClientId.isBlank()) {
            return;
        }
        JSONArray actionResults = event.optJSONArray("actionResults");
        String turnKey = extractTurnKey(event, UUID.randomUUID().toString());
        PreparedView prepared = extractPreparedView(actionResults, expectedClientId, turnKey);
        if (prepared != null) {
            dispatchPreparedAsync(context, origin, prepared);
        }
        if (prepared == null || !"maps".equals(prepared.viewId())) {
            PreparedMapsHandoff mapsHandoff = extractPreparedMapsHandoff(actionResults, expectedClientId, turnKey);
            if (mapsHandoff != null) {
                dispatchMapsHandoffAsync(context, origin, mapsHandoff);
            }
        }
        PreparedBrowserOpen browserOpen = extractPreparedBrowserOpen(
            actionResults,
            expectedClientId,
            turnKey
        );
        if (browserOpen != null) {
            dispatchBrowserOpenAsync(context, origin, browserOpen, reviewer);
        }
    }

    /** Dispatches any prepared {@code VIEWS}, Maps, or {@code BROWSER_OPEN} handoff found inside a unary JSON reply body. */
    public static void handleUnaryReplyBytesAsync(
        Context context,
        ViewOrigin origin,
        byte[] replyBody,
        String expectedClientId
    ) {
        handleUnaryReplyBytesAsync(context, origin, replyBody, expectedClientId, null, null);
    }

    /** Dispatches any prepared {@code VIEWS}, Maps, or {@code BROWSER_OPEN} handoff found inside a unary JSON reply body. */
    public static void handleUnaryReplyBytesAsync(
        Context context,
        ViewOrigin origin,
        byte[] replyBody,
        String expectedClientId,
        BrowserOpenReviewer reviewer
    ) {
        handleUnaryReplyBytesAsync(context, origin, replyBody, expectedClientId, reviewer, null);
    }

    /** Dispatches any prepared {@code VIEWS}, Maps, or {@code BROWSER_OPEN} handoff found inside a unary JSON reply body. */
    public static void handleUnaryReplyBytesAsync(
        Context context,
        ViewOrigin origin,
        byte[] replyBody,
        String expectedClientId,
        BrowserOpenReviewer reviewer,
        String turnPrompt
    ) {
        if (context == null || origin == null || replyBody == null || replyBody.length == 0
            || expectedClientId == null || expectedClientId.isBlank()) {
            return;
        }
        try {
            JSONObject root = new JSONObject(new String(replyBody, StandardCharsets.UTF_8));
            JSONArray actionResults = root.optJSONArray("actionResults");
            String turnKey = extractTurnKey(root, UUID.randomUUID().toString());
            PreparedView prepared = extractPreparedView(actionResults, expectedClientId, turnKey, turnPrompt);
            if (prepared != null) {
                dispatchPreparedAsync(context, origin, prepared);
            }
            if (prepared == null || !"maps".equals(prepared.viewId())) {
                PreparedMapsHandoff mapsHandoff = extractPreparedMapsHandoff(actionResults, expectedClientId, turnKey);
                if (mapsHandoff != null) {
                    dispatchMapsHandoffAsync(context, origin, mapsHandoff);
                }
            }
            PreparedBrowserOpen browserOpen = extractPreparedBrowserOpen(
                actionResults,
                expectedClientId,
                turnKey
            );
            if (browserOpen != null) {
                dispatchBrowserOpenAsync(context, origin, browserOpen, reviewer);
            }
        } catch (JSONException ignored) {
        }
    }

    /** Extracts the last matching prepared {@code BROWSER_OPEN} handoff across SSE lines. */
    public static PreparedBrowserOpen extractPreparedBrowserOpenFromSseText(String sseText, String expectedClientId) {
        if (sseText == null || sseText.isEmpty() || expectedClientId == null || expectedClientId.isBlank()) {
            return null;
        }
        SseViewScanner scanner = new SseViewScanner(expectedClientId);
        scanner.acceptChunk(sseText.getBytes(StandardCharsets.UTF_8));
        scanner.finish();
        return scanner.latestBrowserOpen();
    }

    /** Extracts the last matching prepared {@code VIEWS} handoff across SSE lines. */
    public static PreparedView extractPreparedViewFromSseText(String sseText, String expectedClientId) {
        if (sseText == null || sseText.isEmpty() || expectedClientId == null || expectedClientId.isBlank()) {
            return null;
        }
        SseViewScanner scanner = new SseViewScanner(expectedClientId);
        scanner.acceptChunk(sseText.getBytes(StandardCharsets.UTF_8));
        scanner.finish();
        return scanner.latest();
    }

    private static JSONObject parseSsePayloadObject(String line) {
        if (line == null || line.isEmpty() || line.startsWith(":") || line.startsWith("event:")) return null;
        String payload = line.startsWith("data:") ? line.substring(5).trim() : line;
        if (payload.isEmpty() || "[DONE]".equals(payload)) return null;
        try {
            return new JSONObject(payload);
        } catch (JSONException ignored) {
            return null;
        }
    }

    private static boolean claimDedupAllow(String requestId) {
        if (requestId == null || requestId.isBlank()) return false;
        return CLAIMED_REQUEST_IDS.add(requestId);
    }

    private static boolean browserOpenDedupAllow(String requestKey) {
        if (requestKey == null || requestKey.isBlank()) return false;
        return CLAIMED_BROWSER_OPEN_KEYS.add(requestKey);
    }

    private static boolean handoffDedupAllow(String requestKey) {
        if (requestKey == null || requestKey.isBlank()) return false;
        long now = System.currentTimeMillis();
        synchronized (RECENT_HANDOFF_MS) {
            Long previous = RECENT_HANDOFF_MS.get(requestKey);
            if (previous != null && (now - previous) < HANDOFF_DEDUP_WINDOW_MS) {
                return false;
            }
            RECENT_HANDOFF_MS.put(requestKey, now);
            return true;
        }
    }

    private static void bumpTurnEpoch(String clientId) {
        if (clientId == null || clientId.isBlank()) return;
        TURN_EPOCHS.computeIfAbsent(clientId, ignored -> new AtomicLong(0L)).incrementAndGet();
        if (TURN_EPOCHS.size() > MAX_RECENT_REQUEST_IDS) {
            TURN_EPOCHS.clear();
        }
    }

    private static long currentTurnEpoch(String clientId) {
        if (clientId == null || clientId.isBlank()) return 0L;
        AtomicLong counter = TURN_EPOCHS.get(clientId);
        return counter == null ? 0L : counter.get();
    }

    private static String encodeQueryValue(String value) {
        return URLEncoder.encode(value.trim(), StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String blankToNull(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean hasCoordinateKeys(JSONObject placeObj) {
        if (placeObj == null) return false;
        if (placeObj.has("coordinates") && !placeObj.isNull("coordinates")) return true;
        String[] keys = new String[] { "latitude", "lat", "longitude", "lng", "lon" };
        for (String key : keys) {
            if (placeObj.has(key) && !placeObj.isNull(key)) return true;
        }
        return false;
    }

    private static Double extractCoordinate(JSONObject placeObj, boolean latitude) {
        if (placeObj == null) return null;
        JSONObject coords = placeObj.optJSONObject("coordinates");
        if (coords != null) {
            Double nested = readFiniteNumber(coords, latitude ? new String[] { "latitude", "lat" } : new String[] { "longitude", "lng", "lon" });
            if (nested != null) return nested;
        }
        return readFiniteNumber(placeObj, latitude ? new String[] { "latitude", "lat" } : new String[] { "longitude", "lng", "lon" });
    }

    private static Double readFiniteNumber(JSONObject obj, String[] keys) {
        for (String key : keys) {
            if (!obj.has(key) || obj.isNull(key)) continue;
            double value = obj.optDouble(key, Double.NaN);
            if (Double.isFinite(value)) return value;
        }
        return null;
    }

    private static String normalizeTravelMode(String raw) {
        if (raw == null || raw.isBlank()) return "drive";
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "w", "walk", "walking", "foot" -> "walk";
            case "b", "bike", "bicycle", "cycling" -> "bicycle";
            case "r", "transit" -> "transit";
            default -> "drive";
        };
    }

    private static String normalizeBrowserSubaction(String raw) {
        if (raw == null || raw.isBlank()) return null;
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "back" -> "back";
            case "forward" -> "forward";
            case "reload", "refresh" -> "reload";
            default -> null;
        };
    }

    /** Executes the full claim -> native launch + overlay collapse -> interact-result handoff synchronously. */
    public static boolean executePreparedView(
        PreparedView prepared,
        AlphaSuitePolicy policy,
        LaunchExecutor executor,
        AgentRpc rpc
    ) {
        if (prepared == null || policy == null || executor == null || !executor.mayLaunch()) return false;
        if (prepared.isMapsHandoff()) {
            PreparedMapsHandoff handoff = PreparedMapsHandoff.deserialize(prepared.subview());
            return executeMapsHandoff(handoff, policy, executor);
        }
        if (prepared.isBrowserCommand()) {
            return launchBrowserCommand(policy, executor, prepared.subview(), null);
        }
        if (rpc == null) return false;
        try {
            JSONObject claimReq = new JSONObject()
                .put("requestId", prepared.requestId())
                .put("clientId", prepared.clientId())
                .put("viewId", prepared.viewId())
                .put("viewType", prepared.viewType())
                .put("installationId", prepared.installationId());
            if (prepared.isSavedNote()) {
                claimReq.put("targetProtocol", NOTES_EDITOR_PROTOCOL);
            }
            AgentChannel.Response claimResp = rpc.request(
                "POST",
                ROUTE_INTERACT_CLAIM,
                claimReq.toString().getBytes(StandardCharsets.UTF_8)
            ).get(AGENT_RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (claimResp == null || claimResp.status() != 200 || claimResp.body() == null) {
                return false;
            }
            JSONObject claimJson = new JSONObject(new String(claimResp.body(), StandardCharsets.UTF_8));
            String claimId = claimJson.optString("claimId", "").trim();
            if (claimId.isEmpty() || !executor.isCurrent()) return false;
            JSONObject savedTarget = claimJson.optJSONObject("target");

            boolean switched;
            if (!executor.mayLaunch()) {
                switched = false;
            } else if ("maps".equals(prepared.viewId())
                && prepared.subview() != null
                && prepared.subview().startsWith(MAPS_HANDOFF_SUBVIEW_PREFIX)) {
                PreparedMapsHandoff handoff = PreparedMapsHandoff.deserialize(
                    prepared.subview().substring(MAPS_HANDOFF_SUBVIEW_PREFIX.length())
                );
                switched = handoff != null
                    ? launchMapsHandoff(policy, executor, handoff, claimId)
                    : launchView(policy, executor, prepared.viewId(), claimId, false, savedTarget);
            } else if (prepared.isTelegramSavedMessages()) {
                switched = launchTelegramSavedMessages(policy, executor, claimId);
            } else {
                switched = launchView(policy, executor, prepared.viewId(), claimId, prepared.isSavedNote(), savedTarget);
            }
            JSONObject resultObj = new JSONObject().put("switched", switched);
            if (prepared.isSavedNote() && switched && savedTarget != null) {
                resultObj.put("shown", savedTarget);
            }
            JSONObject resultReq = new JSONObject()
                .put("requestId", prepared.requestId())
                .put("clientId", prepared.clientId())
                .put("viewId", prepared.viewId())
                .put("viewType", prepared.viewType())
                .put("installationId", prepared.installationId())
                .put("claimId", claimId)
                .put("success", switched)
                .put("result", resultObj);
            if (!executor.isCurrent()) return false;
            var settled = rpc.request(
                "POST",
                ROUTE_INTERACT_RESULT,
                resultReq.toString().getBytes(StandardCharsets.UTF_8)
            ).get(AGENT_RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            return switched && settled != null && settled.status() >= 200 && settled.status() < 300 && executor.isCurrent();
        } catch (Exception failed) {
            warnQuietly("View handoff failed for " + prepared.viewId() + ": " + failed.getMessage());
            return false;
        }
    }

    private static boolean confirmsSavedMessages(ActionOpenReceipt receipt) {
        if (receipt == null || !receipt.switched() || receipt.resultJson() == null
            || (receipt.errorCode() != null && !receipt.errorCode().isEmpty())) return false;
        try {
            JSONObject result = new JSONObject(receipt.resultJson());
            return "telegram".equals(result.opt("view")) && "saved-messages".equals(result.opt("target"));
        } catch (JSONException invalid) {
            return false;
        }
    }

    private static boolean launchTelegramSavedMessages(AlphaSuitePolicy policy, LaunchExecutor executor, String claimId) {
        if (claimId == null || claimId.isBlank() || !executor.isCurrent()) return false;
        String deepUri = AlphaIpcContract.SCHEME_ALPHA + "://telegram/saved";
        String payload = "{\"view\":\"Telegram\",\"target\":\"saved-messages\"}";
        for (AlphaSuitePolicy.AppRule rule : AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "telegram")) {
            String pkg = rule.applicationId();
            if (!executor.isSignedAlphaInstalled(pkg)) continue;
            CompletableFuture<Boolean> opened = new CompletableFuture<>();
            if (!executor.launchAgentOpenWithReceipt(pkg, deepUri, claimId, payload,
                receipt -> opened.complete(confirmsSavedMessages(receipt)))) continue;
            if (!executor.isCurrent()) return false;
            executor.collapseOverlay();
            if (!Boolean.TRUE.equals(confirmation(opened, executor, TELEGRAM_SAVED_CALLBACK_TIMEOUT_MS))) return false;
            recordLaunchedView("telegram", executor.origin());
            return true;
        }
        return false;
    }

    /** Launches an Alpha view or subview (or Home) via pure-native APK first, collapsing the floating sheet on success. */
    public static boolean launchView(
        AlphaSuitePolicy policy,
        LaunchExecutor executor,
        String rawViewId,
        String claimId,
        boolean savedNote,
        JSONObject savedTarget
    ) {
        if (policy == null || executor == null || rawViewId == null || rawViewId.isBlank() || !executor.mayLaunch()) return false;
        ViewTarget route = resolveViewRoute(rawViewId);
        if (route == null) return false;
        if (route.home()) {
            clearLastLaunchedView();
            AlphaContextRegistryService.clearForegroundRegistered();
            AlphaAgentBrokerService.clearRecentNativeCaller();
            executor.collapseOverlay();
            return executor.mayLaunch() && executor.launchHome();
        }
        if ("back".equals(route.canonicalViewId())) {
            clearLastLaunchedView();
            AlphaContextRegistryService.clearForegroundRegistered();
            AlphaAgentBrokerService.clearRecentNativeCaller();
            executor.collapseOverlayForBack();
            return executor.mayLaunch() && executor.performBack() && executor.isCurrent();
        }
        if (route.systemSettingsAction() != null && !route.systemSettingsAction().isBlank()) {
            if (executor.launchSystemSettings(route.systemSettingsAction())) {
                recordLaunchedView(route.canonicalViewId(), executor.origin());
                executor.collapseOverlay();
                return true;
            }
            if (route.fallbackSystemSettingsAction() != null
                && !route.fallbackSystemSettingsAction().isBlank()
                && executor.launchSystemSettings(route.fallbackSystemSettingsAction())) {
                recordLaunchedView(route.canonicalViewId(), executor.origin());
                executor.collapseOverlay();
                return true;
            }
        }
        String noteId = null;
        if (savedNote) {
            if (!"notes".equals(route.appKey()) || savedTarget == null
                || !"saved-note".equals(savedTarget.optString("kind", ""))) {
                return false;
            }
            noteId = savedTarget.optString("noteId", "").trim();
            if (noteId.isEmpty()) return false;
        }
        List<AlphaSuitePolicy.AppRule> candidates = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, route.appKey());
        if (candidates.isEmpty()) return false;
        String deepUri = buildLaunchUri(route, noteId);
        String payloadJson = buildLaunchPayload(route, savedNote, savedTarget);
        for (AlphaSuitePolicy.AppRule rule : candidates) {
            String pkg = rule.applicationId();
            if (!executor.isSignedAlphaInstalled(pkg)) continue;
            if ("updates".equals(route.settingsRoute()) && !OS_SETTINGS_PACKAGE.equals(pkg)) continue;
            if (OS_SETTINGS_PACKAGE.equals(pkg)) {
                String settingsRoute = route.settingsRoute() == null ? "hub" : route.settingsRoute();
                if (executor.launchSettingsRoute(pkg, settingsRoute) || (!"updates".equals(settingsRoute) && executor.launchPackage(pkg))) {
                    recordLaunchedView(route.canonicalViewId(), executor.origin());
                    executor.collapseOverlay();
                    return true;
                }
                continue;
            }
            boolean awaitCallback = savedNote || (claimId != null && !claimId.isEmpty());
            CompletableFuture<Boolean> callbackResult = awaitCallback ? new CompletableFuture<>() : null;
            boolean overlayCollapsed = false;
            if (deepUri != null && !deepUri.isEmpty()
                && executor.launchAgentOpen(
                    pkg,
                    deepUri,
                    claimId,
                    payloadJson,
                    callbackResult == null ? null : callbackResult::complete
                )) {
                if (!executor.isCurrent()) return false;
                recordLaunchedView(route.canonicalViewId(), executor.origin());
                if (shouldForceCollapseOverlayForView(route)) {
                    executor.collapseOverlayForBrowserPage();
                } else {
                    executor.collapseOverlay();
                }
                overlayCollapsed = true;
                if (!awaitCallback) {
                    return true;
                }
                Boolean confirmed = confirmation(callbackResult, executor,
                    savedNote ? SAVED_NOTE_CALLBACK_TIMEOUT_MS
                        : "files".equals(route.appKey()) ? FILES_CALLBACK_TIMEOUT_MS : ACTION_CALLBACK_TIMEOUT_MS);
                if (Boolean.TRUE.equals(confirmed)) return true;
                if (!executor.isCurrent()) return false;
                clearLastLaunchedView();
                if (confirmed == null || savedNote || !isRootRoute(route)) return false;
            }
            if (!savedNote && !"drive".equals(route.appKey()) && executor.mayLaunch() && executor.launchPackage(pkg)) {
                recordLaunchedView(route.canonicalViewId(), executor.origin());
                if (!overlayCollapsed) {
                    if (shouldForceCollapseOverlayForView(route)) {
                        executor.collapseOverlayForBrowserPage();
                    } else {
                        executor.collapseOverlay();
                    }
                }
                return true;
            }
        }
        return false;
    }

    private static boolean isRootRoute(ViewTarget route) {
        String path = route.agentOpenPath();
        return path == null || path.isEmpty() || "/".equals(path);
    }

    static boolean shouldForceCollapseOverlayForView(ViewTarget route) {
        if (route == null) return false;
        String appKey = route.appKey();
        return "camera".equals(appKey) || "browser".equals(appKey);
    }

    static String buildLaunchUri(ViewTarget route, String noteId) {
        if (noteId != null && !noteId.isEmpty() && "notes".equals(route.appKey())) {
            String encoded = URLEncoder.encode(noteId, StandardCharsets.UTF_8).replace("+", "%20");
            return AlphaIpcContract.SCHEME_ALPHA + "://notes/note/" + encoded;
        }
        return route.buildAlphaUri();
    }

    private static String buildLaunchPayload(ViewTarget route, boolean savedNote, JSONObject savedTarget) {
        try {
            JSONObject obj = new JSONObject();
            String viewName = capitalize(route.appKey());
            obj.put("view", viewName);
            switch (route.canonicalViewId()) {
                case "world" -> obj.put("clockTab", "World");
                case "alarms" -> obj.put("clockTab", "Alarms");
                case "timers" -> obj.put("clockTab", "Timers");
                case "stopwatch" -> obj.put("clockTab", "Stopwatch");
                case "new-reminder" -> obj.put("reminderForm", "new");
                case "reminders" -> obj.put("reminderForm", "lists");
                case "bookmarks" -> obj.put("browserLibrary", "bookmarks");
                case "browser-history" -> obj.put("browserLibrary", "browser-history");
                case "photo-library" -> obj.put("photoTab", "photo-library");
                case "albums" -> obj.put("photoTab", "albums");
                case "downloads" -> obj.put("filesPlace", "Downloads");
                case "all-files" -> obj.put("filesPlace", "All");
                case "documents" -> obj.put("filesPlace", "Documents");
                case "files-trash" -> obj.put("filesPlace", "Trash");
                case "chats" -> obj.put("chats", true);
                case "telegram-saved-messages" -> obj.put("target", "saved-messages");
                default -> { }
            }
            if (savedNote && savedTarget != null) {
                obj.put("subview", NOTES_EDITOR_PROTOCOL);
                obj.put("target", savedTarget);
            }
            return obj.toString();
        } catch (JSONException ignored) {
            return "";
        }
    }

    private static String capitalize(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return Character.toUpperCase(raw.charAt(0)) + raw.substring(1);
    }

    private static String currentTimeZoneId() {
        try {
            return ZoneId.systemDefault().getId();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static String currentLocalDay(String timeZoneId) {
        try {
            ZoneId zone = isValidZoneName(timeZoneId) ? ZoneId.of(timeZoneId.trim()) : ZoneId.systemDefault();
            return LocalDate.ofInstant(Instant.now(), zone).toString();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static boolean isValidZoneName(String raw) {
        if (raw == null) return false;
        String trimmed = raw.trim();
        return !trimmed.isEmpty() && trimmed.length() <= 64 && ZONE_NAME_PATTERN.matcher(trimmed).matches();
    }

    private static boolean isValidLocalDay(String raw) {
        return raw != null && LOCAL_DAY_PATTERN.matcher(raw.trim()).matches();
    }

    private static JSONObject toObservationLocationJson(AlphaHeadlessLocationProvider.LocationFix fix) {
        if (fix == null) return null;
        if (!Double.isFinite(fix.latitude()) || !Double.isFinite(fix.longitude())) return null;
        if (fix.latitude() < -90.0 || fix.latitude() > 90.0 || fix.longitude() < -180.0 || fix.longitude() > 180.0) {
            return null;
        }
        if (fix.timestampMs() < 0L) return null;
        try {
            JSONObject obj = new JSONObject()
                .put("latitude", fix.latitude())
                .put("longitude", fix.longitude())
                .put("capturedAt", fix.timestampMs());
            if (Float.isFinite(fix.accuracyMeters()) && fix.accuracyMeters() >= 0f && fix.accuracyMeters() <= 1_000_000f) {
                obj.put("accuracyMeters", Math.round(fix.accuracyMeters() * 10.0) / 10.0);
            }
            return obj;
        } catch (JSONException invalid) {
            return null;
        }
    }

    /** Rechecks the live foreground, device lock and any sensitivity already declared for this turn. */
    public static boolean isTurnSensitive(Context appContext, JSONObject metadata) {
        if (metadata != null) {
            JSONObject obs = metadata.optJSONObject("observation");
            if (obs != null && obs.optBoolean("sensitive", false)) {
                return true;
            }
        }
        try {
            String activeContext = AlphaContextRegistryService.currentActiveContextJson();
            if (activeContext != null && !activeContext.isBlank()) {
                JSONObject root = new JSONObject(activeContext);
                JSONObject snapshot = root.optJSONObject("snapshot");
                JSONObject meta = snapshot == null
                    ? null
                    : (snapshot.optJSONObject("meta") != null
                        ? snapshot.optJSONObject("meta")
                        : snapshot.optJSONObject("metadata"));
                String route = root.optString("route", "").trim();
                if (root.optBoolean("sensitive", false)
                    || (snapshot != null && snapshot.optBoolean("sensitive", false))
                    || (meta != null && "true".equalsIgnoreCase(meta.optString("private", "")))
                    || "/browser/private".equals(route)) {
                    return true;
                }
            }
        } catch (JSONException | RuntimeException ignored) {
        }
        if (appContext != null) {
            try {
                UserManager users = appContext.getSystemService(UserManager.class);
                if (users != null && !users.isUserUnlocked()) {
                    return true;
                }
            } catch (RuntimeException ignored) {
            }
        }
        try {
            AlphaAccessibilityService a11y = AlphaAccessibilityService.live();
            if (a11y != null) {
                String pkg = a11y.currentForegroundPackage();
                String act = a11y.currentForegroundActivity();
                if (isSensitiveForegroundTarget(pkg, act)) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    static boolean isSensitiveForegroundTarget(String packageName, String activityName) {
        if (packageName == null || packageName.isBlank()) return false;
        String pkg = packageName.trim();
        if ("com.android.systemui".equals(pkg) || "com.android.settings".equals(pkg)) {
            return false;
        }
        if (pkg.startsWith("ai.alphacompute.") && !pkg.endsWith(".wallet")) {
            return false;
        }
        return AlphaControlPolicy.isBlockedTarget(pkg, activityName == null ? "" : activityName.trim());
    }

    private static void warnQuietly(String message) {
        try {
            Log.w(TAG, message);
        } catch (RuntimeException ignored) {
        }
    }

    private static boolean isInstalledSignedPackage(Context context, String packageName) {
        if (context == null || packageName == null || packageName.isBlank()) return false;
        return AlphaIpcContract.hasCoreSignature(context, packageName);
    }

    /** Creates the live Android {@link LaunchExecutor} bound to {@code context}. */
    public static LaunchExecutor createAndroidExecutor(Context context) {
        return createAndroidExecutor(context, new ViewOrigin(AgentService.channel()));
    }

    static LaunchExecutor createAndroidExecutor(Context context, ViewOrigin origin) {
        Context appContext = context.getApplicationContext();
        AlphaAgentService.Session session = AlphaAgentService.servingSession(appContext);
        return new LaunchExecutor() {
            @Override public ViewOrigin origin() { return origin; }

            @Override public boolean isCurrent() {
                return session != null && origin != null && origin.channel() == AgentService.channel()
                    && session.epoch() == origin.epoch() && origin.current()
                    && session.equals(AlphaAgentService.servingSession(appContext));
            }

            @Override public boolean isSignedAlphaInstalled(String packageName) {
                return isCurrent() && isInstalledSignedPackage(appContext, packageName);
            }

            @Override public boolean launchAgentOpen(
                String packageName,
                String rawUri,
                String claimId,
                String payloadJson,
                Consumer<Boolean> onCallbackResult
            ) {
                return launchAgentOpenWithReceipt(
                    packageName,
                    rawUri,
                    claimId,
                    payloadJson,
                    onCallbackResult == null ? null : receipt -> onCallbackResult.accept(receipt != null && receipt.switched())
                );
            }

            @Override public boolean launchAgentOpenWithReceipt(
                String packageName,
                String rawUri,
                String claimId,
                String payloadJson,
                Consumer<ActionOpenReceipt> onReceipt
            ) {
                PackageManager pm = appContext.getPackageManager();
                if (pm == null || rawUri == null || rawUri.isBlank()) return false;
                Uri uri = Uri.parse(rawUri);
                if (!isSignedAlphaInstalled(packageName)) return false;
                Intent intent = new Intent(AlphaIpcContract.ACTION_AGENT_OPEN, uri)
                    .setPackage(packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(AlphaIpcContract.EXTRA_NONCE, UUID.randomUUID().toString());
                if (claimId != null && !claimId.isEmpty()) {
                    intent.putExtra(AlphaIpcContract.EXTRA_CLAIM_ID, claimId);
                }
                if (onReceipt != null) {
                    IAlphaActionCallback.Stub callback = new IAlphaActionCallback.Stub() {
                        @Override public void onResult(String id, boolean switched, String resultJson, String errorCode) {
                            if (claimId != null && !claimId.equals(id)) return;
                            long identity = android.os.Binder.clearCallingIdentity();
                            try {
                                onReceipt.accept(isCurrent()
                                    ? new ActionOpenReceipt(switched, resultJson, errorCode)
                                    : new ActionOpenReceipt(false, null, AlphaIpcContract.FAIL_NOT_READY));
                            } finally {
                                android.os.Binder.restoreCallingIdentity(identity);
                            }
                        }
                    };
                    Bundle extras = new Bundle();
                    extras.putBinder(AlphaIpcContract.EXTRA_CALLBACK, callback.asBinder());
                    intent.putExtras(extras);
                }
                if (payloadJson != null && !payloadJson.isEmpty()) {
                    intent.putExtra(AlphaIpcContract.EXTRA_PAYLOAD, payloadJson);
                }
                if (pm.resolveActivity(intent, 0) == null) {
                    return false;
                }
                if (!isCurrent() || !AlphaCorePluginDispatch.scopeAgentOpen(appContext, intent, session)) return false;
                try {
                    Bundle options = Build.VERSION.SDK_INT >= 34
                        ? ActivityOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
                        : null;
                    if (!mayLaunch()) return false;
                    appContext.startActivity(intent, options);
                    return true;
                } catch (RuntimeException unavailable) {
                    return false;
                }
            }

            @Override public boolean launchSettingsRoute(String packageName, String route) {
                if (!isSignedAlphaInstalled(packageName)) return false;
                PackageManager pm = appContext.getPackageManager();
                if (pm == null) return false;
                Intent intent = new Intent(OS_SETTINGS_OPEN_ACTION)
                    .setPackage(packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (route != null && !route.isBlank()) {
                    intent.putExtra(OS_SETTINGS_EXTRA_ROUTE, route.trim());
                }
                if (pm.resolveActivity(intent, 0) == null) {
                    return false;
                }
                try {
                    if (!mayLaunch()) return false;
                    Bundle options = "updates".equals(route) && Build.VERSION.SDK_INT >= 35
                        ? ActivityOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
                        : null;
                    appContext.startActivity(intent, options);
                    return true;
                } catch (RuntimeException unavailable) {
                    return false;
                }
            }

            @Override public boolean launchSystemSettings(String action) {
                PackageManager pm = appContext.getPackageManager();
                if (pm == null || action == null || action.isBlank()) return false;
                Intent intent = new Intent(action.trim()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (pm.resolveActivity(intent, 0) == null) {
                    return false;
                }
                try {
                    if (!mayLaunch()) return false;
                    appContext.startActivity(intent);
                    return true;
                } catch (RuntimeException unavailable) {
                    return false;
                }
            }

            @Override public boolean launchPackage(String packageName) {
                if (!isSignedAlphaInstalled(packageName)) return false;
                PackageManager pm = appContext.getPackageManager();
                if (pm == null || packageName == null || packageName.isBlank()) return false;
                Intent intent = pm.getLaunchIntentForPackage(packageName);
                if (intent == null) return false;
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    if (!mayLaunch()) return false;
                    appContext.startActivity(intent);
                    return true;
                } catch (RuntimeException unavailable) {
                    return false;
                }
            }

            @Override public boolean launchHome() {
                Intent home = new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    if (!mayLaunch()) return false;
                    appContext.startActivity(home);
                    return true;
                } catch (RuntimeException fallback) {
                    AlphaAccessibilityService a11y = AlphaAccessibilityService.live();
                    return mayLaunch() && a11y != null && a11y.runGlobalAction("home");
                }
            }

            @Override public boolean performBack() {
                if (!mayLaunch()) return false;
                LaunchExecutor self = this;
                String defaultHomePackage = resolveDefaultHomePackage(appContext);
                BackNavigationProbe probe = new BackNavigationProbe() {
                    private CountDownLatch transitionLatch;
                    private AlphaAccessibilityService registeredService;

                    @Override public String foregroundPackage() {
                        AlphaAccessibilityService live = AlphaAccessibilityService.live();
                        if (live != null) {
                            String pkg = live.currentForegroundPackage();
                            if (pkg != null && !pkg.isBlank()) return pkg;
                        }
                        return AlphaContextRegistryService.currentActiveContextPackage();
                    }

                    @Override public String foregroundActivity() {
                        AlphaAccessibilityService live = AlphaAccessibilityService.live();
                        return live == null ? "" : live.currentForegroundActivity();
                    }

                    @Override public String activeContextSnapshot() {
                        return AlphaContextRegistryService.currentActiveContextJson();
                    }

                    @Override public String windowSignature() {
                        AlphaAccessibilityService live = AlphaAccessibilityService.live();
                        return live == null ? "" : live.windowSignature();
                    }

                    @Override public boolean isLauncherPackage(String packageName) {
                        return AlphaHeadlessViewOpenHandler.isLauncherPackage(packageName, defaultHomePackage);
                    }

                    @Override public void prepareTransitionWatch() {
                        transitionLatch = new CountDownLatch(1);
                        registeredService = AlphaAccessibilityService.live();
                        if (registeredService != null) {
                            registeredService.registerWindowChangeLatch(transitionLatch);
                        }
                        AlphaContextRegistryService.registerContextChangeLatch(transitionLatch);
                    }

                    @Override public boolean dispatchBack() {
                        if (!self.mayLaunch()) return false;
                        AlphaAccessibilityService a11y = AlphaAccessibilityService.live();
                        if (a11y != null && a11y.runGlobalAction("back")) {
                            return true;
                        }
                        AlphaControlBridgeClient bridge = new AlphaControlBridgeClient(appContext);
                        try {
                            if (bridge.connect(500L) && bridge.supportsInjectEvents() && self.mayLaunch()) {
                                boolean down = bridge.injectKeyEvent(KeyEvent.KEYCODE_BACK, 0, KeyEvent.ACTION_DOWN);
                                boolean up = bridge.injectKeyEvent(KeyEvent.KEYCODE_BACK, 0, KeyEvent.ACTION_UP);
                                if (down && up) {
                                    return true;
                                }
                            }
                        } catch (RuntimeException ignored) {
                        } finally {
                            bridge.disconnect();
                        }
                        return false;
                    }

                    @Override public boolean awaitTransition(long timeoutMs) {
                        CountDownLatch latch = transitionLatch;
                        if (latch == null || timeoutMs <= 0L) return false;
                        try {
                            return latch.await(timeoutMs, TimeUnit.MILLISECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            return false;
                        }
                    }

                    @Override public void finishTransitionWatch() {
                        CountDownLatch latch = transitionLatch;
                        transitionLatch = null;
                        AlphaAccessibilityService service = registeredService;
                        registeredService = null;
                        if (service != null) {
                            service.unregisterWindowChangeLatch(latch);
                        }
                        AlphaContextRegistryService.unregisterContextChangeLatch(latch);
                    }

                    @Override public boolean launchHome() {
                        return self.launchHome();
                    }
                };
                return performBackWithRootFallback(probe, BACK_TRANSITION_TIMEOUT_MS);
            }

            @Override public void collapseOverlay() {
                if (!BuildConfig.ALPHA_CORE_HEADLESS || !isCurrent()) return;
                try {
                    AlphaFloatingOverlayController.shared(appContext).collapseToPillForViewOpen(false);
                } catch (RuntimeException ignored) {
                }
            }

            @Override public void collapseOverlayForBrowserPage() {
                if (!BuildConfig.ALPHA_CORE_HEADLESS || !isCurrent()) return;
                try {
                    AlphaFloatingOverlayController.shared(appContext).collapseToPillForViewOpen(true);
                } catch (RuntimeException ignored) {
                }
            }

            @Override public void collapseOverlayForBack() {
                if (!BuildConfig.ALPHA_CORE_HEADLESS || !isCurrent()) return;
                try {
                    AlphaFloatingOverlayController.shared(appContext).collapseToPillForBackSync(400L);
                } catch (RuntimeException ignored) {
                }
            }
        };
    }
}

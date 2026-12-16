package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.BackgroundReading;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.alphaphone.overlay.AlphaDisplayRequest;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.eliza.plugins.signin.CloudRequestPolicy;
import ai.eliza.plugins.signin.CloudRequests;
import ai.eliza.plugins.signin.CredentialPolicy;
import ai.eliza.plugins.signin.CredentialReader;
import ai.eliza.plugins.signin.DeviceCustody;
import ai.eliza.plugins.signin.LargeBodyGrant;
import ai.eliza.plugins.system.SystemDeviceReader;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Looper;
import android.os.PowerManager;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Reads bounded live device status (battery, volumes, appearance, account, app build) for turn context. */
public final class AlphaHeadlessPhoneStatus {
    private static final String ACCOUNT_CONTACT_PREFS = "alpha_account_contact_v1";
    private static final String KEY_USER_ID = "user_id";
    private static final String KEY_ORG_ID = "org_id";
    private static final String KEY_CREDENTIAL_ID = "credential_id";
    private static final String KEY_CONTACT = "contact";
    private static final String CAPACITOR_CONFIG = "capacitor.config.json";
    private static final String ROUTE_USER_PROFILE = "/api/v1/user";
    private static final int MAX_CONTACT_LENGTH = 320;
    private static final int MAX_USER_REPLY_BYTES = 256 * 1024;
    private static final long REQUESTED_READING_MS = 600L;
    private static final BackgroundReading<BatteryFacts> BATTERY = new BackgroundReading<>("battery");
    private static final BackgroundReading<JSONArray> VOLUMES = new BackgroundReading<>("volumes");
    private static final BackgroundReading<JSONObject> ACCOUNT = new BackgroundReading<>("account");
    private static final BackgroundReading<String> APPEARANCE = new BackgroundReading<>("appearance");
    private static final BackgroundReading<Integer> TEXT_SIZE = new BackgroundReading<>("text-size");
    private static final Pattern REQUEST_START = Pattern.compile(
        "^(?:hey alpha[, ]+)?(?:please )?(?:(?:can|could|would) you (?:please )?)?(?:(?:show me|tell me|give me|read|check|report)(?: on)? )?"
            + "(?:(?:what(?:'s| is| are)?|how(?:'s| is)|how much|how many|which|is|are|am|do i have|who am|how (?:big|large) is) )?"
    );
    private static final Pattern REQUEST_END = Pattern.compile("(?:,? (?:right now|now|please))?[?!.]{0,3}$");
    private static final Pattern OWNER = Pattern.compile("^(?:(?:my|the|this|i|it) )?(?:(?:phone|device|alpha)(?:'s)? )?(?:current )?");
    private static final Pattern CONJUNCTION = Pattern.compile(", (?:and )?| and ");

    private enum Reading {
        POWER("(?:battery(?: (?:level|life|percent(?:age)?|status|charge|power|saver))?|charge|charging|plugged in|power sav(?:er|ing)(?: mode)?)"
            + "(?: (?:at|left|remaining|low|on|off|enabled|is left|do i have(?: left)?|i have left|am i at|is remaining))?"),
        SOUND("(?:(?:media|music|ring|ringer|alarm|notification|sound) )?volumes?(?: (?:level|levels|at|set to|muted))?"
            + "|how loud is (?:it|(?:my |the )?(?:phone|media|ringer|alarm|volume))"),
        IDENTITY("(?:account|email address)(?: (?:am i (?:signed|logged) in (?:as|with|to)|signed in|on file|am i using))?(?: (?:to|on) alpha)?"
            + "|(?:signed|logged) in(?: (?:as|to alpha|with alpha))?"),
        THEME("(?:appearance|theme|dark mode|light mode)(?: (?:on|enabled|am i using))?"),
        SIZE("(?:text|font) size(?: (?:at|set to|am i using))?");

        final Pattern subject;

        Reading(String pattern) {
            subject = Pattern.compile(pattern);
        }

        static EnumSet<Reading> requested(String words) {
            EnumSet<Reading> requested = EnumSet.noneOf(Reading.class);
            if (words == null || words.isBlank()) return requested;
            String question = words.trim().toLowerCase(Locale.ROOT).replace('’', '\'').replaceAll("\\s+", " ");
            String body = REQUEST_END.matcher(REQUEST_START.matcher(question).replaceFirst("")).replaceFirst("");
            for (String clause : CONJUNCTION.split(body)) {
                String topic = OWNER.matcher(clause).replaceFirst("");
                Reading match = null;
                for (Reading reading : values()) {
                    if (reading.subject.matcher(topic).matches()) {
                        match = reading;
                        break;
                    }
                }
                if (match == null) return EnumSet.noneOf(Reading.class);
                requested.add(match);
            }
            return requested;
        }
    }

    private static final long CONTACT_FETCH_DEADLINE_MS = 4_000L;
    private static final long CONTACT_FETCH_BACKOFF_MS = 60_000L;

    private static final Object ACCOUNT_CONTACT_LOCK = new Object();
    private static final Object CLOUD_CLIENT_LOCK = new Object();
    private static volatile boolean cloudClientInitialized;
    private static volatile CloudRequests cloudClient;
    private static final Map<String, Long> LAST_FETCH_ATTEMPT_MS = new ConcurrentHashMap<>();
    private static final Map<String, CompletableFuture<String>> IN_FLIGHT_CONTACT_FETCH = new ConcurrentHashMap<>();
    private static final ExecutorService ACCOUNT_FETCH_EXECUTOR = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "AlphaAccountContactFetch");
        thread.setDaemon(true);
        return thread;
    });
    private static final ScheduledExecutorService ACCOUNT_FETCH_DEADLINES = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "AlphaAccountContactDeadline");
        thread.setDaemon(true);
        return thread;
    });

    private AlphaHeadlessPhoneStatus() {}

    /** The local battery API can report charging or plug state even when capacity is unknown. */
    public record BatteryFacts(Integer percent, Boolean charging, Boolean plugged, Boolean powerSave) {}

    static CompletableFuture<JSONObject> battery(Context context) {
        return BATTERY.request(() -> readBattery(context)).thenApply(power -> {
            if (power == null) return null;
            try {
                return buildBatteryJson(power.percent(), power.charging(), power.plugged(), power.powerSave());
            } catch (JSONException unavailable) {
                return null;
            }
        });
    }

    private static void awaitRequested(CompletableFuture<?> pending) {
        if (Looper.myLooper() == Looper.getMainLooper()) return;
        try {
            pending.get(REQUESTED_READING_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException unavailable) {
        }
    }

    /** A direct battery query from a loopback request worker uses the same deadline as a spoken question. */
    public static BatteryFacts requestedBattery(Context context) {
        var answer = BATTERY.request(() -> readBattery(context));
        awaitRequested(answer);
        return answer.isCompletedExceptionally() ? null : answer.getNow(null);
    }

    /** Only a direct question may wait for the requested fields, together on one deadline and never on the main thread. */
    static JSONObject readPhoneStatusJson(Context context, String words) {
        if (context == null) return null;
        JSONObject status = new JSONObject();
        try {
            status.putOpt("app", readAppJson());
            EnumSet<Reading> requested = Reading.requested(words);
            if (requested.isEmpty()) return status;
            Context app = context.getApplicationContext();
            Map<String, CompletableFuture<?>> pending = new java.util.LinkedHashMap<>();
            if (requested.contains(Reading.POWER)) pending.put("battery", battery(app));
            if (requested.contains(Reading.SOUND)) pending.put("volumes", VOLUMES.request(() -> readVolumesJson(app)));
            if (requested.contains(Reading.IDENTITY)) pending.put("account", ACCOUNT.request(() -> readAccountJson(app)));
            if (requested.contains(Reading.THEME)) pending.put("appearance", APPEARANCE.request(() -> readAppearance(app)));
            if (requested.contains(Reading.SIZE)) pending.put("textSize", TEXT_SIZE.request(() -> {
                int size = AlphaDisplayRequest.readTextSize(app);
                return size > 0 ? size : null;
            }));
            if (!pending.isEmpty()) awaitRequested(CompletableFuture.allOf(pending.values().toArray(new CompletableFuture<?>[0])));
            for (var field : pending.entrySet()) {
                if (!field.getValue().isCompletedExceptionally()) status.putOpt(field.getKey(), field.getValue().getNow(null));
            }
        } catch (JSONException | RuntimeException unavailable) {
        }
        return status.length() > 0 ? status : null;
    }

    static JSONObject buildBatteryJson(Integer percent, Boolean charging, Boolean plugged, Boolean powerSave)
        throws JSONException {
        if (percent == null || percent < 0 || percent > 100) return null;
        JSONObject out = new JSONObject().put("percent", percent.intValue());
        if (charging != null) out.put("charging", charging.booleanValue());
        if (plugged != null) out.put("plugged", plugged.booleanValue());
        if (powerSave != null) out.put("powerSave", powerSave.booleanValue());
        return out;
    }

    static int volumePercent(int current, int max) {
        if (max <= 0 || current < 0 || current > max) return -1;
        return Math.max(0, Math.min(100, Math.round((current * 100f) / (float) max)));
    }

    static String mapAppearance(String rawThemeMode) {
        if (rawThemeMode == null || rawThemeMode.isBlank()) return null;
        String candidate = rawThemeMode.trim();
        if (candidate.startsWith("{")) {
            try {
                JSONObject json = new JSONObject(candidate);
                for (String key : new String[] { "appearance", "theme", "mode" }) {
                    String value = json.optString(key, "").trim();
                    if (!value.isEmpty()) {
                        candidate = value;
                        break;
                    }
                }
            } catch (JSONException ignored) {
                return null;
            }
        }
        String lower = candidate.trim().toLowerCase(Locale.ROOT);
        if ("light".equals(lower) || "crisp_light".equals(lower) || "crisp-light".equals(lower)) {
            return "light";
        }
        if ("system".equals(lower) || "material_you".equals(lower) || "material-you".equals(lower)) {
            return "system";
        }
        if ("dark".equals(lower) || "ink_dark".equals(lower) || "ink-dark".equals(lower)
            || "tokyo_night".equals(lower) || "tokyo-night".equals(lower)
            || "alpha_ink".equals(lower) || "alpha-ink".equals(lower) || "amoled".equals(lower)) {
            return "dark";
        }
        return "dark";
    }

    static String mapVolumeStream(String androidStream) {
        if (androidStream == null) return null;
        return switch (androidStream.trim().toLowerCase(Locale.ROOT)) {
            case "music", "media" -> "media";
            case "ring" -> "ring";
            case "alarm" -> "alarm";
            default -> null;
        };
    }

    private static BatteryFacts readBattery(Context appContext) {
        Integer percent = null;
        Boolean charging = null;
        Boolean plugged = null;
        Boolean powerSave = null;
        try {
            Intent sticky = appContext.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (sticky != null) {
                int level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (level >= 0 && scale > 0 && level <= scale) percent = Math.round(level * 100f / scale);
                int plugFlags = sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1);
                if (plugFlags >= 0) plugged = plugFlags != 0;
                int status = sticky.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                if (status >= 0) charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL;
            }
        } catch (RuntimeException ignored) {
        }
        if (percent == null || charging == null) {
            try {
                BatteryManager manager = appContext.getSystemService(BatteryManager.class);
                if (manager != null) {
                    if (percent == null) {
                        int capacity = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                        if (capacity >= 0 && capacity <= 100) percent = capacity;
                    }
                    if (charging == null) charging = manager.isCharging();
                }
            } catch (RuntimeException ignored) {
            }
        }
        try {
            PowerManager pm = appContext.getSystemService(PowerManager.class);
            if (pm != null) powerSave = pm.isPowerSaveMode();
        } catch (RuntimeException ignored) {
        }
        return new BatteryFacts(percent, charging, plugged, powerSave);
    }

    private static JSONArray readVolumesJson(Context appContext) {
        try {
            var settings = new SystemDeviceReader(appContext).readDeviceSettings();
            if (settings == null || settings.getVolumes() == null) return null;
            JSONArray out = new JSONArray();
            for (var volume : settings.getVolumes()) {
                if (volume == null) continue;
                String mapped = mapVolumeStream(volume.getStream());
                if (mapped == null) continue;
                int pct = volumePercent(volume.getCurrent(), volume.getMax());
                if (pct < 0) continue;
                out.put(new JSONObject().put("stream", mapped).put("percent", pct));
            }
            return out.length() > 0 ? out : null;
        } catch (JSONException | RuntimeException ignored) {
            return null;
        }
    }

    private static String readAppearance(Context appContext) {
        try {
            String raw = BuildConfig.ALPHA_CORE_HEADLESS ? AlphaDisplayRequest.readTheme(appContext)
                : AlphaPreferencesProvider.readForCore(appContext, AlphaIpcContract.KEY_APPEARANCE);
            return mapAppearance(raw);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** True when {@code target} addresses the signed-in user profile endpoint ({@code /api/v1/user}). */
    public static boolean isUserProfileTarget(String target) {
        if (target == null) return false;
        String bare = target.trim();
        int query = bare.indexOf('?');
        if (query >= 0) bare = bare.substring(0, query);
        return ROUTE_USER_PROFILE.equals(bare);
    }

    /**
     * Parses a {@code GET /api/v1/user} JSON reply and persists the signed-in contact (email, or phone
     * when email is absent) in Core-private storage strictly bound to the currently active credential.
     */
    public static String recordAccountContactFromUserReply(
        Context context,
        String expectedUserId,
        String expectedOrganizationId,
        String expectedCredentialId,
        byte[] replyBytes
    ) {
        if (context == null || isBlank(expectedUserId) || isBlank(expectedOrganizationId) || isBlank(expectedCredentialId)) {
            return null;
        }
        String contact = extractAccountContactFromUserReply(expectedUserId, expectedOrganizationId, replyBytes);
        if (contact == null) return null;
        Context appContext = context.getApplicationContext();
        synchronized (ACCOUNT_CONTACT_LOCK) {
            if (!isCurrentActiveCredential(appContext, expectedUserId, expectedOrganizationId, expectedCredentialId)) {
                return null;
            }
            writeAccountContactLocked(appContext, expectedUserId, expectedOrganizationId, expectedCredentialId, contact);
            LAST_FETCH_ATTEMPT_MS.remove(expectedCredentialId);
            return contact;
        }
    }

    /** Clears Core-private cached account contact state (called on sign-out, expiry, or credential switch). */
    public static void clearAccountContact(Context context) {
        synchronized (ACCOUNT_CONTACT_LOCK) {
            if (context != null) {
                SharedPreferences prefs = accountContactPrefs(context.getApplicationContext());
                if (prefs != null) {
                    prefs.edit().clear().apply();
                }
            }
            LAST_FETCH_ATTEMPT_MS.clear();
            for (CompletableFuture<String> pending : IN_FLIGHT_CONTACT_FETCH.values()) {
                pending.cancel(false);
            }
            IN_FLIGHT_CONTACT_FETCH.clear();
        }
    }

    /**
     * Reconciles Core-private cached account contact against the current active credential: clears stale
     * entries when signed out or switched, and warms the active account's contact asynchronously if absent.
     */
    public static void reconcileAccountContactAsync(Context context) {
        if (context == null) return;
        Context appContext = context.getApplicationContext();
        try {
            CredentialReader.Credential active = readActiveSignedInCredential(appContext);
            if (active == null) {
                clearAccountContact(appContext);
                return;
            }
            String userId = active.account().userId();
            String orgId = active.account().organizationId();
            String credentialId = active.credentialId();
            if (readVerifiedAccountContact(appContext, userId, orgId, credentialId) != null) {
                return;
            }
            startAccountContactFetch(appContext, userId, orgId, credentialId);
        } catch (RuntimeException ignored) {
        }
    }

    /** Pure helper extracting the owner's email (or phone fallback) from a {@code GET /api/v1/user} body. */
    static String extractAccountContactFromUserReply(
        String expectedUserId,
        String expectedOrganizationId,
        byte[] replyBytes
    ) {
        if (isBlank(expectedUserId) || isBlank(expectedOrganizationId)
            || replyBytes == null || replyBytes.length == 0 || replyBytes.length > MAX_USER_REPLY_BYTES) {
            return null;
        }
        try {
            JSONObject root = new JSONObject(new String(replyBytes, StandardCharsets.UTF_8));
            Object rawData = root.opt("data");
            JSONObject user = rawData instanceof JSONObject nested ? nested : root;
            String replyUserId = optNonBlankString(user, "id");
            if (replyUserId == null) replyUserId = optNonBlankString(user, "user_id");
            if (replyUserId != null && !expectedUserId.equals(replyUserId)) {
                return null;
            }
            String replyOrgId = optNonBlankString(user, "organization_id");
            if (replyOrgId == null && user.opt("organization") instanceof JSONObject orgObj) {
                replyOrgId = optNonBlankString(orgObj, "id");
            }
            if (replyOrgId != null && !expectedOrganizationId.equals(replyOrgId)) {
                return null;
            }
            String email = sanitizeContact(optNonBlankString(user, "email"));
            if (email != null) return email;
            return sanitizeContact(optNonBlankString(user, "phone"));
        } catch (JSONException | RuntimeException ignored) {
            return null;
        }
    }

    /** Sanitizes a single-line account contact value matching {@code PhoneStatus.account.contact} constraints. */
    static String sanitizeContact(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_CONTACT_LENGTH) return null;
        for (int i = 0; i < trimmed.length(); ) {
            char ch = trimmed.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 >= trimmed.length() || !Character.isLowSurrogate(trimmed.charAt(i + 1))) {
                    return null;
                }
                i += 2;
                continue;
            }
            if (Character.isLowSurrogate(ch)) {
                return null;
            }
            if (Character.isISOControl(ch)
                || ch == '\u2028' || ch == '\u2029'
                || (ch >= '\u202A' && ch <= '\u202E')
                || (ch >= '\u2066' && ch <= '\u2069')) {
                return null;
            }
            i++;
        }
        return trimmed;
    }

    static void recordAccountContactForTest(
        Context context,
        String userId,
        String orgId,
        String credentialId,
        String contact
    ) {
        String clean = sanitizeContact(contact);
        if (context == null || isBlank(userId) || isBlank(orgId) || isBlank(credentialId) || clean == null) return;
        synchronized (ACCOUNT_CONTACT_LOCK) {
            writeAccountContactLocked(context.getApplicationContext(), userId, orgId, credentialId, clean);
        }
    }

    static String readVerifiedAccountContact(
        Context appContext,
        String userId,
        String orgId,
        String credentialId
    ) {
        if (appContext == null || isBlank(userId) || isBlank(orgId) || isBlank(credentialId)) return null;
        synchronized (ACCOUNT_CONTACT_LOCK) {
            SharedPreferences prefs = accountContactPrefs(appContext);
            if (prefs == null) return null;
            String storedUser = prefs.getString(KEY_USER_ID, null);
            String storedOrg = prefs.getString(KEY_ORG_ID, null);
            String storedCred = prefs.getString(KEY_CREDENTIAL_ID, null);
            String storedContact = prefs.getString(KEY_CONTACT, null);
            if (storedUser == null && storedOrg == null && storedCred == null && storedContact == null) {
                return null;
            }
            String clean = sanitizeContact(storedContact);
            if (userId.equals(storedUser)
                && orgId.equals(storedOrg)
                && credentialId.equals(storedCred)
                && clean != null) {
                return clean;
            }
            prefs.edit().clear().apply();
            return null;
        }
    }

    private static JSONObject readAccountJson(Context appContext) {
        try {
            CredentialReader reader = DeviceCustody.reader(appContext, BuildConfig.CLOUD_API_ORIGIN);
            if (reader == null) return null;
            CredentialReader.Credential active = reader.current();
            boolean signedIn = isSignedInCredential(active);
            JSONObject account = new JSONObject().put("signedIn", signedIn);
            if (!signedIn) {
                clearAccountContact(appContext);
                return account;
            }
            String userId = active.account().userId();
            String orgId = active.account().organizationId();
            String credentialId = active.credentialId();
            String contact = readVerifiedAccountContact(appContext, userId, orgId, credentialId);
            if (contact == null) {
                startAccountContactFetch(appContext, userId, orgId, credentialId);
            }
            if (!isCurrentActiveCredential(appContext, userId, orgId, credentialId)) {
                return null;
            }
            if (contact != null) {
                account.put("contact", contact);
            }
            return account;
        } catch (JSONException | RuntimeException ignored) {
            return null;
        }
    }

    private static CompletableFuture<String> startAccountContactFetch(
        Context appContext,
        String userId,
        String orgId,
        String credentialId
    ) {
        if (appContext == null || isBlank(userId) || isBlank(orgId) || isBlank(credentialId)) return null;
        String origin = BuildConfig.CLOUD_API_ORIGIN;
        if (isBlank(origin)) return null;
        CompletableFuture<String> existing = IN_FLIGHT_CONTACT_FETCH.get(credentialId);
        if (existing != null) return existing;
        long now = System.currentTimeMillis();
        Long lastAttempt = LAST_FETCH_ATTEMPT_MS.get(credentialId);
        if (lastAttempt != null && now - lastAttempt < CONTACT_FETCH_BACKOFF_MS) {
            return null;
        }
        CloudRequests client = resolveCloudClient(appContext);
        if (client == null) return null;
        CompletableFuture<String> created = new CompletableFuture<>();
        CompletableFuture<String> prior = IN_FLIGHT_CONTACT_FETCH.putIfAbsent(credentialId, created);
        if (prior != null) return prior;
        LAST_FETCH_ATTEMPT_MS.put(credentialId, now);
        ACCOUNT_FETCH_EXECUTOR.execute(() -> {
            String result = null;
            try {
                result = fetchAccountContactFromCloud(appContext, client, origin, userId, orgId, credentialId);
            } catch (RuntimeException ignored) {
            } finally {
                created.complete(result);
                IN_FLIGHT_CONTACT_FETCH.remove(credentialId, created);
            }
        });
        return created;
    }

    private static String fetchAccountContactFromCloud(
        Context appContext,
        CloudRequests client,
        String origin,
        String userId,
        String orgId,
        String credentialId
    ) {
        CloudRequests.Custody custody = DeviceCustody.cloud(appContext, origin);
        if (custody == null || !isCurrentActiveCredential(custody.credentials(), userId, orgId, credentialId)) {
            return null;
        }
        String callName = "core-account-contact:" + UUID.randomUUID();
        CloudRequests.Call call = client.open(callName);
        if (call == null) return null;
        ScheduledFuture<?> deadline = ACCOUNT_FETCH_DEADLINES.schedule(
            () -> client.cancel(callName),
            CONTACT_FETCH_DEADLINE_MS,
            TimeUnit.MILLISECONDS
        );
        try (var changes = custody.credentials().listen(notice -> {
            if (notice instanceof CredentialPolicy.Notice.SignedOutNotice
                || notice instanceof CredentialPolicy.Notice.ExpiredNotice
                || notice instanceof CredentialPolicy.Notice.Announce) {
                client.cancel(callName);
            }
        })) {
            if (!isCurrentActiveCredential(custody.credentials(), userId, orgId, credentialId)) {
                return null;
            }
            CloudRequests.Outcome outcome = client.sendOpened(
                call,
                origin,
                custody,
                "GET",
                ROUTE_USER_PROFILE,
                Map.of(),
                null,
                credentialId,
                false
            );
            if (!(outcome instanceof CloudRequests.Answered answered)
                || answered.status() != 200
                || answered.body() == null) {
                return null;
            }
            String contact = extractAccountContactFromUserReply(userId, orgId, answered.body());
            if (contact == null) return null;
            synchronized (ACCOUNT_CONTACT_LOCK) {
                if (!isCurrentActiveCredential(custody.credentials(), userId, orgId, credentialId)) {
                    return null;
                }
                writeAccountContactLocked(appContext, userId, orgId, credentialId, contact);
                LAST_FETCH_ATTEMPT_MS.remove(credentialId);
                return contact;
            }
        } catch (RuntimeException unavailable) {
            return null;
        } finally {
            deadline.cancel(false);
            client.release(call);
        }
    }

    private static CloudRequests resolveCloudClient(Context appContext) {
        if (!cloudClientInitialized) {
            synchronized (CLOUD_CLIENT_LOCK) {
                if (!cloudClientInitialized) {
                    try {
                        CloudRequestPolicy policy = new CloudRequestPolicy(loadCloudRoutesJson(appContext));
                        if (policy.loaded()) {
                            cloudClient = new CloudRequests(policy, new LargeBodyGrant(appContext.getCacheDir()));
                        }
                    } catch (RuntimeException ignored) {
                    }
                    cloudClientInitialized = true;
                }
            }
        }
        return cloudClient;
    }

    private static String loadCloudRoutesJson(Context context) {
        try (InputStream in = context.getAssets().open(CAPACITOR_CONFIG)) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            for (int n; (n = in.read(chunk)) != -1; ) {
                buffer.write(chunk, 0, n);
            }
            JSONObject root = new JSONObject(buffer.toString(StandardCharsets.UTF_8.name()));
            JSONObject plugins = root.optJSONObject("plugins");
            JSONObject cloud = plugins == null ? null : plugins.optJSONObject("ElizaCloud");
            JSONArray routes = cloud == null ? null : cloud.optJSONArray("routes");
            return routes == null ? null : routes.toString();
        } catch (IOException | JSONException | RuntimeException unavailable) {
            return null;
        }
    }

    private static CredentialReader.Credential readActiveSignedInCredential(Context appContext) {
        try {
            CredentialReader reader = DeviceCustody.reader(appContext, BuildConfig.CLOUD_API_ORIGIN);
            if (reader == null) return null;
            CredentialReader.Credential active = reader.current();
            return isSignedInCredential(active) ? active : null;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static boolean isCurrentActiveCredential(
        Context appContext,
        String userId,
        String orgId,
        String credentialId
    ) {
        CredentialReader.Credential active = readActiveSignedInCredential(appContext);
        return matchesCredential(active, userId, orgId, credentialId);
    }

    private static boolean isCurrentActiveCredential(
        CredentialReader reader,
        String userId,
        String orgId,
        String credentialId
    ) {
        if (reader == null) return false;
        try {
            return matchesCredential(reader.current(), userId, orgId, credentialId);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static boolean isSignedInCredential(CredentialReader.Credential active) {
        return active != null
            && active.account() != null
            && active.account().complete()
            && !isBlank(active.credentialId())
            && (active.keyExpiresAt() <= 0L || active.keyExpiresAt() > System.currentTimeMillis());
    }

    private static boolean matchesCredential(
        CredentialReader.Credential active,
        String userId,
        String orgId,
        String credentialId
    ) {
        return isSignedInCredential(active)
            && userId.equals(active.account().userId())
            && orgId.equals(active.account().organizationId())
            && credentialId.equals(active.credentialId());
    }

    private static void writeAccountContactLocked(
        Context appContext,
        String userId,
        String orgId,
        String credentialId,
        String contact
    ) {
        SharedPreferences prefs = accountContactPrefs(appContext);
        if (prefs == null) return;
        prefs.edit()
            .putString(KEY_USER_ID, userId)
            .putString(KEY_ORG_ID, orgId)
            .putString(KEY_CREDENTIAL_ID, credentialId)
            .putString(KEY_CONTACT, contact)
            .apply();
    }

    private static SharedPreferences accountContactPrefs(Context appContext) {
        try {
            return appContext.getSharedPreferences(ACCOUNT_CONTACT_PREFS, Context.MODE_PRIVATE);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static String optNonBlankString(JSONObject obj, String key) {
        if (obj == null || key == null) return null;
        Object raw = obj.opt(key);
        if (!(raw instanceof String value)) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static JSONObject readAppJson() {
        try {
            if (BuildConfig.VERSION_CODE <= 0) return null;
            JSONObject app = new JSONObject().put("build", BuildConfig.VERSION_CODE);
            if (BuildConfig.VERSION_NAME != null && !BuildConfig.VERSION_NAME.isBlank()) {
                app.put("version", BuildConfig.VERSION_NAME.trim());
            }
            return app;
        } catch (JSONException ignored) {
            return null;
        }
    }
}

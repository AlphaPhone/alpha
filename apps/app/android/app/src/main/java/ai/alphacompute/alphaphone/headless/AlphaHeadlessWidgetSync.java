package ai.alphacompute.alphaphone.headless;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.InboxNoticeDelivery;
import ai.alphacompute.alphaphone.widget.AlphaBriefWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaClockWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaCommsWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaDayWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaMailWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaWidgetTheme;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.plugins.signin.CloudRequestPolicy;
import ai.eliza.plugins.signin.CloudRequests;
import ai.eliza.plugins.signin.DeviceCustody;
import ai.eliza.plugins.signin.LargeBodyGrant;
import android.Manifest;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.Telephony;
import android.util.Log;
import androidx.core.content.ContextCompat;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Periodically synchronizes Headless Core home screen widgets (Day, Brief, Comms, Mail, Clock)
 * from the resident agent's canonical HTTP endpoints and Alpha Cloud Gmail reads whenever serving.
 */
public final class AlphaHeadlessWidgetSync {
    private static final String TAG = "AlphaHeadlessWidgets";
    private static final String CAPACITOR_CONFIG = "capacitor.config.json";
    private static final String CLOUD_ACCOUNTS_PATH = "/api/v1/eliza/google/accounts?side=owner";
    private static final String CLOUD_GMAIL_SEARCH_PATH = "/api/v1/eliza/google/gmail/search";
    private static final Set<String> GMAIL_READ_CAPABILITIES = Set.of(
        "google.gmail.triage",
        "google.gmail.mailbox",
        "google.gmail.manage",
        "google.gmail.drafts",
        "google.gmail.send"
    );
    private static final int MAX_SLACK_ACCOUNTS = 5;
    private static final long SYNC_INTERVAL_MS = 5L * 60L * 1000L;
    private static final long ENDPOINT_TIMEOUT_MS = 4_000L;

    public record HttpReply(int status, String body) {}

    @FunctionalInterface
    public interface AgentRequester {
        CompletableFuture<HttpReply> request(String method, String path, byte[] body, Map<String, String> headers);
    }

    @FunctionalInterface
    public interface CloudRequester {
        HttpReply get(String path);
    }

    public record SyncReport(
        boolean dayUpdated,
        boolean briefUpdated,
        boolean commsUpdated,
        boolean mailUpdated,
        boolean clockUpdated
    ) {}

    private static final Object INSTANCE_LOCK = new Object();
    private static volatile AlphaHeadlessWidgetSync instance;

    private final Context appContext;
    private final AgentRequester requester;
    private final CloudRequester cloudRequester;
    private final BooleanSupplier isServing;
    private final IntSupplier unreadSmsCounter;
    private final LongSupplier clockMs;
    private final AtomicBoolean started = new AtomicBoolean(false);
    private static final SyncReport NO_UPDATES = new SyncReport(false, false, false, false, false);
    private final AtomicBoolean syncQueued = new AtomicBoolean(false);
    private final Object publication = new Object();
    private volatile long revision;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "AlphaHeadlessWidgetSync");
        thread.setDaemon(true);
        return thread;
    });

    private AutoCloseable readySub;
    private AutoCloseable mailChangeSub;
    private ScheduledFuture<?> periodicTask;

    public static AlphaHeadlessWidgetSync shared(Context context) {
        AlphaHeadlessWidgetSync existing = instance;
        if (existing != null) return existing;
        synchronized (INSTANCE_LOCK) {
            if (instance == null) {
                Context appCtx = context.getApplicationContext();
                instance = new AlphaHeadlessWidgetSync(
                    appCtx,
                    AlphaHeadlessWidgetSync::defaultAgentRequest,
                    new DefaultCloudRequester(appCtx),
                    () -> AlphaAgentService.servingSession(appCtx) != null,
                    () -> readUnreadSmsCount(appCtx),
                    System::currentTimeMillis
                );
            }
            return instance;
        }
    }

    AlphaHeadlessWidgetSync(
        Context appContext,
        AgentRequester requester,
        BooleanSupplier isServing,
        IntSupplier unreadSmsCounter,
        LongSupplier clockMs
    ) {
        this(appContext, requester, null, isServing, unreadSmsCounter, clockMs);
    }

    AlphaHeadlessWidgetSync(
        Context appContext,
        AgentRequester requester,
        CloudRequester cloudRequester,
        BooleanSupplier isServing,
        IntSupplier unreadSmsCounter,
        LongSupplier clockMs
    ) {
        this.appContext = appContext.getApplicationContext();
        this.requester = requester;
        this.cloudRequester = cloudRequester;
        this.isServing = isServing;
        this.unreadSmsCounter = unreadSmsCounter;
        this.clockMs = clockMs;
    }

    public void start() {
        if (!BuildConfig.ALPHA_CORE_HEADLESS) return;
        if (!started.compareAndSet(false, true)) return;
        custodyChanged();
        readySub = AlphaAgentService.onReady(this::triggerSyncAsync);
        try {
            mailChangeSub = InboxNoticeDelivery.subscribeChanges(appContext, this::triggerSyncAsync);
        } catch (RuntimeException ignored) {
            mailChangeSub = null;
        }
        periodicTask = scheduler.scheduleWithFixedDelay(
            this::syncOnceSafe,
            15_000L,
            SYNC_INTERVAL_MS,
            TimeUnit.MILLISECONDS
        );
    }

    public void custodyChanged() {
        synchronized (publication) {
            revision++;
            var cache = appContext.getSharedPreferences(AlphaWidgetTheme.CACHE_PREFS, Context.MODE_PRIVATE);
            cache.edit().clear().apply();
            try {
                AlphaWidgetTheme.refreshAllWidgets(appContext);
            } catch (RuntimeException unavailable) {
                Log.w(TAG, "Widget host unavailable while retiring old summaries");
            }
        }
        triggerSyncAsync();
    }

    public void stop() {
        if (!started.compareAndSet(true, false)) return;
        synchronized (publication) {
            revision++;
        }
        if (readySub != null) {
            try {
                readySub.close();
            } catch (Exception ignored) {
            }
            readySub = null;
        }
        if (mailChangeSub != null) {
            try {
                mailChangeSub.close();
            } catch (Exception ignored) {
            }
            mailChangeSub = null;
        }
        if (periodicTask != null) {
            periodicTask.cancel(false);
            periodicTask = null;
        }
    }

    public static void onWidgetUpdate(Context context) {
        if (BuildConfig.ALPHA_CORE_HEADLESS) shared(context).triggerSyncAsync();
    }

    public void triggerSyncAsync() {
        if (!started.get() || !syncQueued.compareAndSet(false, true)) return;
        scheduler.execute(() -> {
            syncQueued.set(false);
            syncOnceSafe();
        });
    }

    private void syncOnceSafe() {
        if (!started.get()) return;
        try {
            var manager = AppWidgetManager.getInstance(appContext);
            if (manager == null) return;
            syncOnce(provider -> {
                int[] ids = manager.getAppWidgetIds(new ComponentName(appContext, provider));
                return ids != null && ids.length > 0;
            });
        } catch (RuntimeException failure) {
            Log.w(TAG, "Headless widget sync failed: " + failure.getMessage());
        }
    }

    public SyncReport syncOnce() {
        return syncOnce(provider -> true);
    }

    SyncReport syncOnce(Predicate<Class<? extends AppWidgetProvider>> placed) {
        boolean day = placed.test(AlphaDayWidgetProvider.class);
        boolean brief = placed.test(AlphaBriefWidgetProvider.class);
        boolean comms = placed.test(AlphaCommsWidgetProvider.class);
        boolean mail = placed.test(AlphaMailWidgetProvider.class);
        boolean clock = placed.test(AlphaClockWidgetProvider.class);
        if (!day && !brief && !comms && !mail && !clock) return NO_UPDATES;
        long requested = revision;
        long epoch = AgentService.channel().policy().servingEpoch();
        if (!isServing.getAsBoolean()) return NO_UPDATES;
        JSONObject calendarJson = day ? getJson("/api/lifeops/calendar/feed") : null;
        JSONObject remindersJson = day || brief ? getJson("/api/alpha/reminders") : null;
        JSONObject notesJson = brief ? getJson("/api/notes/state") : null;
        JSONObject clockJson = clock ? getJson("/api/alpha/clock") : null;
        ChannelSummary slackSummary = comms ? fetchSlackSummary(getJson("/api/slack/accounts")) : null;
        JSONObject telegramJson = comms ? getJson("/api/telegram/account/chats?limit=20") : null;
        JSONObject signalJson = comms ? getJson("/api/signal/account/chats?limit=20") : null;
        MailSummary cloudMail = mail ? fetchCloudMailSummary() : null;
        JSONObject notificationsJson = mail && cloudMail == null
            ? getJson("/api/notifications?nativeTransport=true&limit=30")
            : null;

        int smsUnread = comms ? Math.max(0, unreadSmsCounter.getAsInt()) : 0;
        if (!isServing.getAsBoolean()) return NO_UPDATES;
        synchronized (publication) {
            if (revision != requested || AgentService.channel().policy().servingEpoch() != epoch) return NO_UPDATES;
            return new SyncReport(
                day && updateDayWidget(calendarJson, remindersJson),
                brief && updateBriefWidget(notesJson, remindersJson),
                comms && updateCommsWidget(slackSummary, telegramJson, signalJson, smsUnread),
                mail && updateMailWidget(cloudMail, notificationsJson),
                clock && updateClockWidget(clockJson)
            );
        }
    }

    private boolean updateDayWidget(JSONObject calendarJson, JSONObject remindersJson) {
        if (calendarJson == null && remindersJson == null) return false;
        long now = clockMs.getAsLong();
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();

        EventSummary nextEvent = findNextEvent(calendarJson, now, today, zone);
        ReminderStats reminders = parseReminders(remindersJson);

        String title;
        String subtitle;
        if (nextEvent != null) {
            title = nextEvent.title();
            StringBuilder sub = new StringBuilder();
            if (!nextEvent.timeLabel().isEmpty()) {
                sub.append(nextEvent.timeLabel());
            }
            if (reminders.activeCount() > 0) {
                if (sub.length() > 0) sub.append(" - ");
                sub.append(reminders.activeCount()).append(reminders.activeCount() == 1 ? " reminder" : " reminders");
            }
            subtitle = sub.length() > 0 ? sub.toString() : "Upcoming on Calendar";
        } else if (reminders.activeCount() > 0) {
            title = reminders.firstTitle().isEmpty()
                ? reminders.activeCount() + (reminders.activeCount() == 1 ? " reminder due" : " reminders due")
                : reminders.firstTitle();
            subtitle = reminders.activeCount() == 1
                ? "1 active reminder"
                : reminders.activeCount() + " active reminders";
        } else {
            title = "Clear schedule today";
            subtitle = "No upcoming events or reminders";
        }

        AlphaDayWidgetProvider.updateSummary(appContext, title, subtitle);
        return true;
    }

    private boolean updateBriefWidget(JSONObject notesJson, JSONObject remindersJson) {
        if (notesJson == null && remindersJson == null) return false;
        NoteStats notes = parseNotes(notesJson);
        ReminderStats reminders = parseReminders(remindersJson);

        String summary;
        if (!reminders.firstTitle().isEmpty()) {
            summary = reminders.firstTitle();
        } else if (!notes.latestTitle().isEmpty()) {
            summary = notes.latestTitle();
        } else {
            summary = "Your daily brief";
        }

        StringBuilder detail = new StringBuilder();
        if (notes.activeCount() > 0) {
            detail.append(notes.activeCount()).append(notes.activeCount() == 1 ? " note" : " notes");
        }
        if (reminders.activeCount() > 0) {
            if (detail.length() > 0) detail.append(" - ");
            detail.append(reminders.activeCount()).append(reminders.activeCount() == 1 ? " reminder" : " reminders");
        }
        String detailText = detail.length() > 0 ? detail.toString() : "All caught up on notes and reminders";
        String statusMeta = notes.activeCount() > 0 || reminders.activeCount() > 0 ? "Synced" : "Notes & Reminders";

        AlphaBriefWidgetProvider.updateSummary(appContext, summary, detailText, statusMeta);
        return true;
    }

    private boolean updateCommsWidget(ChannelSummary slack, JSONObject telegramJson, JSONObject signalJson, int smsUnread) {
        if (!slack.available() && telegramJson == null && signalJson == null && smsUnread == 0) {
            return false;
        }
        ChannelSummary tg = parseChatList(telegramJson, "Telegram");
        ChannelSummary sig = parseChatList(signalJson, "Signal");

        int totalUnread = smsUnread + tg.unreadCount() + sig.unreadCount() + slack.unreadCount();
        List<String> connected = new ArrayList<>();
        if (smsUnread > 0) connected.add("Messages (" + smsUnread + ")");
        if (tg.available()) connected.add("Telegram");
        if (sig.available()) connected.add("Signal");
        if (slack.available()) connected.add("Slack");

        String headline;
        if (totalUnread > 0) {
            String latest = !tg.latestTitle().isEmpty()
                ? tg.latestTitle()
                : (!sig.latestTitle().isEmpty() ? sig.latestTitle() : slack.latestTitle());
            headline = latest.isEmpty()
                ? totalUnread + (totalUnread == 1 ? " unread message" : " unread messages")
                : latest;
        } else {
            headline = "All caught up";
        }
        String detail = connected.isEmpty()
            ? "Messages, Calls, Telegram, Slack, Signal"
            : String.join(", ", connected);
        String status = connected.isEmpty() ? "Ready" : "Live";

        AlphaCommsWidgetProvider.updateSummary(appContext, headline, detail, totalUnread, status);
        return true;
    }

    private boolean updateMailWidget(MailSummary cloudMail, JSONObject notificationsJson) {
        if (cloudMail != null) {
            if (cloudMail.unreadCount() == 0 && cloudMail.latestSubject().isEmpty()) {
                AlphaMailWidgetProvider.updateSummary(appContext, "Inbox clear", "No unread mail", 0, "Synced");
                return true;
            }
            AlphaMailWidgetProvider.updateSummary(
                appContext,
                cloudMail.latestSubject().isEmpty() ? cloudMail.unreadCount() + " unread" : cloudMail.latestSubject(),
                cloudMail.latestSender().isEmpty() ? "Tap to open Inbox" : cloudMail.latestSender(),
                cloudMail.unreadCount(),
                "Synced"
            );
            return true;
        }
        if (notificationsJson == null) return false;
        JSONArray list = extractArray(notificationsJson, "notifications", "items");
        if (list == null) return false;

        int unreadMail = 0;
        String latestSubject = "";
        String latestSender = "";
        for (int i = 0; i < list.length(); i++) {
            JSONObject row = list.optJSONObject(i);
            if (row == null) continue;
            if (!isMailNotification(row)) continue;
            boolean read = row.optBoolean("read", false) || !row.optString("readAt", "").isEmpty();
            if (!read) {
                unreadMail++;
            }
            if (latestSubject.isEmpty()) {
                latestSubject = firstNonBlank(row, "title", "subject", "summary");
                latestSender = firstNonBlank(row, "body", "subtitle", "sender", "from");
            }
        }
        if (unreadMail == 0 && latestSubject.isEmpty()) {
            AlphaMailWidgetProvider.updateSummary(appContext, "Inbox clear", "No unread mail", 0, "Synced");
            return true;
        }
        AlphaMailWidgetProvider.updateSummary(
            appContext,
            latestSubject.isEmpty() ? unreadMail + " unread" : latestSubject,
            latestSender.isEmpty() ? "Tap to open Inbox" : latestSender,
            unreadMail,
            "Synced"
        );
        return true;
    }

    private boolean updateClockWidget(JSONObject clockJson) {
        if (clockJson == null) return false;
        JSONArray timers = extractArray(clockJson, "timers", "activeTimers");
        if (timers != null) {
            long now = clockMs.getAsLong();
            for (int i = 0; i < timers.length(); i++) {
                JSONObject timer = timers.optJSONObject(i);
                if (timer == null) continue;
                String state = timer.optString("state", timer.optString("status", "")).toLowerCase(Locale.ROOT);
                boolean running = "running".equals(state) || timer.optBoolean("running", false);
                if (!running) continue;
                String label = firstNonBlank(timer, "label", "title", "name");
                long remainingMs = timer.optLong("remainingMs", 0L);
                if (remainingMs <= 0L) {
                    long endsAt = timer.optLong("endAtMs", timer.optLong("endsAtMs", timer.optLong("targetEpochMs", 0L)));
                    if (endsAt > now) remainingMs = endsAt - now;
                }
                String durationText = formatDuration(remainingMs);
                String summary = label.isEmpty() ? "Timer active" : label;
                AlphaClockWidgetProvider.updateSummary(appContext, summary, durationText);
                return true;
            }
        }
        AlphaClockWidgetProvider.updateSummary(appContext, null, null);
        return true;
    }

    private JSONObject getJson(String path) {
        try {
            HttpReply reply = requester.request("GET", path, new byte[0], Map.of())
                .get(ENDPOINT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (reply == null || reply.status() < 200 || reply.status() >= 300 || reply.body() == null || reply.body().isBlank()) {
                return null;
            }
            return new JSONObject(reply.body());
        } catch (Exception unavailable) {
            return null;
        }
    }

    private static CompletableFuture<HttpReply> defaultAgentRequest(
        String method,
        String path,
        byte[] body,
        Map<String, String> headers
    ) {
        return AgentService.channel()
            .request(CallerKind.RENDERER, method, path, body == null ? new byte[0] : body, headers == null ? Map.of() : headers)
            .thenApply(res -> new HttpReply(
                res.status(),
                res.body() == null ? "" : new String(res.body(), StandardCharsets.UTF_8)
            ));
    }

    private static int readUnreadSmsCount(Context context) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            return 0;
        }
        try (Cursor cursor = context.getContentResolver().query(
            Telephony.Sms.Inbox.CONTENT_URI,
            new String[] { Telephony.Sms._ID },
            Telephony.Sms.READ + " = 0",
            null,
            null
        )) {
            return cursor == null ? 0 : Math.min(cursor.getCount(), 999);
        } catch (RuntimeException unavailable) {
            return 0;
        }
    }

    private record EventSummary(String title, String timeLabel, long startMs) {}

    private static EventSummary findNextEvent(JSONObject calendarJson, long nowMs, LocalDate today, ZoneId zone) {
        if (calendarJson == null) return null;
        JSONArray events = extractArray(calendarJson, "events", "items");
        if (events == null) return null;
        DateTimeFormatter timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault());
        EventSummary best = null;
        for (int i = 0; i < events.length(); i++) {
            JSONObject ev = events.optJSONObject(i);
            if (ev == null) continue;
            String title = firstNonBlank(ev, "title", "summary", "name");
            if (title.isEmpty()) continue;
            long startMs = parseTimestampMs(ev, "startAt", "start", "startTime", "startEpochMs");
            long endMs = parseTimestampMs(ev, "endAt", "end", "endTime", "endEpochMs");
            if (startMs <= 0L) continue;
            if (endMs > 0L && endMs < nowMs) continue;
            if (endMs <= 0L && startMs < nowMs - 30L * 60L * 1000L) continue;
            LocalDate eventDate = Instant.ofEpochMilli(startMs).atZone(zone).toLocalDate();
            if (eventDate.isAfter(today.plusDays(1))) continue;
            String timeLabel = Instant.ofEpochMilli(startMs).atZone(zone).format(timeFmt);
            if (best == null || startMs < best.startMs()) {
                best = new EventSummary(title, timeLabel, startMs);
            }
        }
        return best;
    }

    private record ReminderStats(int activeCount, String firstTitle) {}

    private static ReminderStats parseReminders(JSONObject remindersJson) {
        if (remindersJson == null) return new ReminderStats(0, "");
        JSONArray items = extractArray(remindersJson, "items", "reminders");
        if (items == null) return new ReminderStats(0, "");
        int active = 0;
        String first = "";
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            boolean done = item.optBoolean("completed", false)
                || "completed".equalsIgnoreCase(item.optString("status", ""))
                || item.optBoolean("deleted", false);
            if (done) continue;
            active++;
            if (first.isEmpty()) {
                first = firstNonBlank(item, "title", "text", "name");
            }
        }
        return new ReminderStats(active, first);
    }

    private record NoteStats(int activeCount, String latestTitle) {}

    private static NoteStats parseNotes(JSONObject notesJson) {
        if (notesJson == null) return new NoteStats(0, "");
        JSONArray notes = extractArray(notesJson, "notes", "items");
        if (notes == null) return new NoteStats(0, "");
        int active = 0;
        String latest = "";
        for (int i = 0; i < notes.length(); i++) {
            JSONObject note = notes.optJSONObject(i);
            if (note == null) continue;
            boolean trashed = note.optBoolean("trashed", false)
                || note.optBoolean("deleted", false)
                || !note.optString("deletedAt", "").isEmpty();
            if (trashed) continue;
            active++;
            if (latest.isEmpty()) {
                latest = firstNonBlank(note, "title", "preview", "body");
            }
        }
        return new NoteStats(active, latest);
    }

    private record ChannelSummary(boolean available, int unreadCount, String latestTitle) {}

    private record MailSummary(int unreadCount, String latestSubject, String latestSender) {}

    private ChannelSummary fetchSlackSummary(JSONObject slackAccountsJson) {
        if (slackAccountsJson == null) return new ChannelSummary(false, 0, "");
        JSONArray accounts = extractArray(slackAccountsJson, "accounts", "workspaces");
        if (accounts == null || accounts.length() == 0) {
            return new ChannelSummary(false, 0, "");
        }
        int totalUnread = 0;
        String latestTitle = "";
        int limit = Math.min(accounts.length(), MAX_SLACK_ACCOUNTS);
        for (int i = 0; i < limit; i++) {
            JSONObject account = accounts.optJSONObject(i);
            if (account == null) continue;
            String accountId = firstNonBlank(account, "accountId", "id", "teamId");
            if (!isSafePathSegment(accountId)) continue;
            String path = "/api/slack/accounts/" + encodePathSegment(accountId) + "/conversations?section=unread";
            JSONObject convJson = getJson(path);
            if (convJson == null) continue;
            JSONArray conversations = extractArray(convJson, "conversations", "channels", "items");
            if (conversations == null) continue;
            for (int j = 0; j < conversations.length(); j++) {
                JSONObject conv = conversations.optJSONObject(j);
                if (conv == null || conv.optBoolean("muted", false)) continue;
                int count = Math.max(0, conv.optInt("unread", conv.optInt("unreadCount", 0)));
                totalUnread += count;
                if (count > 0 && latestTitle.isEmpty()) {
                    String title = firstNonBlank(conv, "title", "name");
                    if (!title.isEmpty()) {
                        latestTitle = "Slack: " + title;
                    }
                }
            }
        }
        return new ChannelSummary(true, totalUnread, latestTitle);
    }

    private MailSummary fetchCloudMailSummary() {
        if (cloudRequester == null) return null;
        try {
            HttpReply accountsReply = cloudRequester.get(CLOUD_ACCOUNTS_PATH);
            if (accountsReply == null || accountsReply.status() < 200 || accountsReply.status() >= 300
                || accountsReply.body() == null || accountsReply.body().isBlank()) {
                return null;
            }
            String grantId = findMailGrantId(accountsReply.body());
            if (grantId == null) {
                return null;
            }
            String searchPath = CLOUD_GMAIL_SEARCH_PATH
                + "?grantId=" + encodeQueryValue(grantId)
                + "&query=" + encodeQueryValue("in:inbox is:unread")
                + "&maxResults=10";
            HttpReply searchReply = cloudRequester.get(searchPath);
            if (searchReply == null || searchReply.status() < 200 || searchReply.status() >= 300
                || searchReply.body() == null || searchReply.body().isBlank()) {
                return null;
            }
            return parseCloudMailSearch(searchReply.body());
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    static String findMailGrantId(String rawAccountsJson) {
        if (rawAccountsJson == null || rawAccountsJson.isBlank()) return null;
        try {
            Object parsed = new JSONTokener(rawAccountsJson.trim()).nextValue();
            JSONArray accounts = null;
            if (parsed instanceof JSONArray arr) {
                accounts = arr;
            } else if (parsed instanceof JSONObject obj) {
                accounts = extractArray(obj, "accounts");
                if (accounts == null) {
                    return extractConnectedMailGrantId(obj);
                }
            }
            if (accounts == null) return null;
            for (int i = 0; i < accounts.length(); i++) {
                String grantId = extractConnectedMailGrantId(accounts.optJSONObject(i));
                if (grantId != null) return grantId;
            }
            return null;
        } catch (JSONException malformed) {
            return null;
        }
    }

    private static String extractConnectedMailGrantId(JSONObject account) {
        if (account == null || !account.optBoolean("connected", false)) return null;
        String grantId = account.optString("connectionId", "").trim();
        if (grantId.isEmpty() || !grantId.matches("[A-Za-z0-9._:@+-]{1,256}")) return null;
        JSONArray caps = account.optJSONArray("grantedCapabilities");
        if (caps == null) return null;
        for (int i = 0; i < caps.length(); i++) {
            String cap = caps.optString(i, "").trim();
            if (GMAIL_READ_CAPABILITIES.contains(cap)) {
                return grantId;
            }
        }
        return null;
    }

    static MailSummary parseCloudMailSearch(String rawSearchJson) {
        if (rawSearchJson == null || rawSearchJson.isBlank()) return null;
        try {
            JSONObject root = new JSONObject(rawSearchJson.trim());
            JSONArray messages = extractArray(root, "messages", "items");
            if (messages == null) return null;
            int unreadCount = 0;
            String latestSubject = "";
            String latestSender = "";
            for (int i = 0; i < messages.length(); i++) {
                JSONObject msg = messages.optJSONObject(i);
                if (msg == null) continue;
                if (!isUnreadCloudMessage(msg)) continue;
                unreadCount++;
                if (latestSubject.isEmpty()) {
                    String subject = firstNonBlank(msg, "subject", "title");
                    latestSubject = subject.isEmpty() ? "(No subject)" : subject;
                    latestSender = formatSenderDisplay(firstNonBlank(msg, "from", "sender"));
                }
            }
            return new MailSummary(unreadCount, latestSubject, latestSender);
        } catch (JSONException malformed) {
            return null;
        }
    }

    private static boolean isUnreadCloudMessage(JSONObject msg) {
        if (msg.has("isUnread")) {
            return msg.optBoolean("isUnread", false);
        }
        JSONArray labels = msg.optJSONArray("labels");
        if (labels != null) {
            for (int i = 0; i < labels.length(); i++) {
                if ("UNREAD".equalsIgnoreCase(labels.optString(i, ""))) {
                    return true;
                }
            }
            return false;
        }
        return true;
    }

    static String formatSenderDisplay(String rawFrom) {
        if (rawFrom == null || rawFrom.isBlank()) return "";
        String trimmed = rawFrom.trim();
        int lt = trimmed.indexOf('<');
        if (lt > 0) {
            String display = trimmed.substring(0, lt).trim();
            if (display.startsWith("\"") && display.endsWith("\"") && display.length() >= 2) {
                display = display.substring(1, display.length() - 1).trim();
            }
            if (!display.isEmpty()) return display;
        }
        if (trimmed.startsWith("<") && trimmed.endsWith(">") && trimmed.length() > 2) {
            return trimmed.substring(1, trimmed.length() - 1).trim();
        }
        return trimmed;
    }

    private static boolean isSafePathSegment(String value) {
        if (value == null || value.isBlank() || value.length() > 128) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '/' || c == '\\' || c == '?' || c == '#' || Character.isWhitespace(c)) {
                return false;
            }
        }
        return true;
    }

    private static String encodePathSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String encodeQueryValue(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static final class DefaultCloudRequester implements CloudRequester {
        private final Context appContext;
        private volatile boolean initialized;
        private volatile CloudRequests cloudRequests;

        DefaultCloudRequester(Context appContext) {
            this.appContext = appContext.getApplicationContext();
        }

        @Override public HttpReply get(String path) {
            CloudRequests client = resolveClient();
            if (client == null || path == null || path.isBlank()) return null;
            String origin = BuildConfig.CLOUD_API_ORIGIN;
            if (origin == null || origin.isBlank()) return null;
            CloudRequests.Outcome outcome = client.send(
                "widget-" + UUID.randomUUID(),
                origin,
                DeviceCustody.cloud(appContext, origin),
                "GET",
                path,
                Map.of("Accept", "application/json"),
                new byte[0],
                null,
                false
            );
            if (!(outcome instanceof CloudRequests.Answered answered)) {
                return null;
            }
            byte[] body = answered.body();
            if (body == null) return null;
            return new HttpReply(answered.status(), new String(body, StandardCharsets.UTF_8));
        }

        private CloudRequests resolveClient() {
            if (!initialized) {
                synchronized (this) {
                    if (!initialized) {
                        CloudRequestPolicy policy = new CloudRequestPolicy(loadCloudRoutesJson(appContext));
                        if (policy.loaded()) {
                            cloudRequests = new CloudRequests(policy, new LargeBodyGrant(appContext.getCacheDir()));
                        }
                        initialized = true;
                    }
                }
            }
            return cloudRequests;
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
            } catch (IOException | JSONException unavailable) {
                return null;
            }
        }
    }

    private static ChannelSummary parseChatList(JSONObject json, String label) {
        if (json == null) return new ChannelSummary(false, 0, "");
        JSONArray chats = extractArray(json, "chats", "conversations", "items");
        if (chats == null) return new ChannelSummary(false, 0, "");
        int unread = Math.max(0, json.optInt("totalUnread", 0));
        int computedUnread = 0;
        String latest = "";
        for (int i = 0; i < chats.length(); i++) {
            JSONObject chat = chats.optJSONObject(i);
            if (chat == null) continue;
            int count = Math.max(0, chat.optInt("unreadCount", chat.optInt("unread", 0)));
            computedUnread += count;
            if (count > 0 && latest.isEmpty()) {
                String name = firstNonBlank(chat, "title", "name", "displayName");
                if (!name.isEmpty()) {
                    latest = label + ": " + name;
                }
            }
        }
        return new ChannelSummary(true, Math.max(unread, computedUnread), latest);
    }

    private static boolean isMailNotification(JSONObject row) {
        String combined = (
            row.optString("source", "") + " "
                + row.optString("category", "") + " "
                + row.optString("kind", "") + " "
                + row.optString("topic", "")
        ).toLowerCase(Locale.ROOT);
        return combined.contains("mail") || combined.contains("inbox") || combined.contains("gmail");
    }

    private static JSONArray extractArray(JSONObject obj, String... keys) {
        if (obj == null) return null;
        for (String key : keys) {
            JSONArray arr = obj.optJSONArray(key);
            if (arr != null) return arr;
        }
        JSONObject data = obj.optJSONObject("data");
        if (data != null) {
            for (String key : keys) {
                JSONArray arr = data.optJSONArray(key);
                if (arr != null) return arr;
            }
        }
        return null;
    }

    private static String firstNonBlank(JSONObject obj, String... keys) {
        if (obj == null) return "";
        for (String key : keys) {
            String value = obj.optString(key, "").trim();
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static long parseTimestampMs(JSONObject obj, String... keys) {
        if (obj == null) return 0L;
        for (String key : keys) {
            Object raw = obj.opt(key);
            if (raw instanceof Number num) {
                long v = num.longValue();
                if (v > 0L) return v;
            } else if (raw instanceof String text && !text.isBlank()) {
                String trimmed = text.trim();
                try {
                    return Instant.parse(trimmed).toEpochMilli();
                } catch (RuntimeException notInstant) {
                    try {
                        return OffsetDateTime.parse(trimmed).toInstant().toEpochMilli();
                    } catch (RuntimeException ignored) {
                    }
                }
            } else if (raw instanceof JSONObject nested) {
                long nestedMs = parseTimestampMs(nested, "dateTime", "iso", "epochMs");
                if (nestedMs > 0L) return nestedMs;
            }
        }
        return 0L;
    }

    private static String formatDuration(long remainingMs) {
        if (remainingMs <= 0L) return "Running";
        long totalSeconds = Math.max(1L, (remainingMs + 999L) / 1000L);
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0L) {
            return String.format(Locale.US, "%dh %02dm left", hours, minutes);
        }
        if (minutes > 0L) {
            return String.format(Locale.US, "%dm %02ds left", minutes, seconds);
        }
        return seconds + "s left";
    }
}

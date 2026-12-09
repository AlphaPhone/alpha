package ai.alphacompute.alphaphone.headless;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.widget.AlphaBriefWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaClockWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaCommsWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaDayWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaMailWidgetProvider;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.Telephony;
import android.util.Log;
import androidx.core.content.ContextCompat;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Periodically synchronizes Headless Core home screen widgets (Day, Brief, Comms, Mail, Clock)
 * from the resident agent's canonical HTTP endpoints whenever the agent is serving.
 */
public final class AlphaHeadlessWidgetSync {
    private static final String TAG = "AlphaHeadlessWidgets";
    private static final long SYNC_INTERVAL_MS = 5L * 60L * 1000L;
    private static final long ENDPOINT_TIMEOUT_MS = 4_000L;

    public record HttpReply(int status, String body) {}

    @FunctionalInterface
    public interface AgentRequester {
        CompletableFuture<HttpReply> request(String method, String path, byte[] body, Map<String, String> headers);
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
    private final BooleanSupplier isServing;
    private final IntSupplier unreadSmsCounter;
    private final LongSupplier clockMs;
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicBoolean syncInFlight = new AtomicBoolean(false);
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "AlphaHeadlessWidgetSync");
        thread.setDaemon(true);
        return thread;
    });

    private AutoCloseable readySub;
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
                    () -> AgentService.channel().policy().serving(),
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
        this.appContext = appContext.getApplicationContext();
        this.requester = requester;
        this.isServing = isServing;
        this.unreadSmsCounter = unreadSmsCounter;
        this.clockMs = clockMs;
    }

    public void start() {
        if (!BuildConfig.ALPHA_CORE_HEADLESS) return;
        if (!started.compareAndSet(false, true)) return;
        readySub = AlphaAgentService.onReady(this::triggerSyncAsync);
        periodicTask = scheduler.scheduleWithFixedDelay(
            this::syncOnceSafe,
            15_000L,
            SYNC_INTERVAL_MS,
            TimeUnit.MILLISECONDS
        );
        if (isServing.getAsBoolean()) {
            triggerSyncAsync();
        }
    }

    public void stop() {
        if (!started.compareAndSet(true, false)) return;
        if (readySub != null) {
            try {
                readySub.close();
            } catch (Exception ignored) {
            }
            readySub = null;
        }
        if (periodicTask != null) {
            periodicTask.cancel(false);
            periodicTask = null;
        }
    }

    public void triggerSyncAsync() {
        if (scheduler.isShutdown()) return;
        scheduler.execute(this::syncOnceSafe);
    }

    private void syncOnceSafe() {
        if (!isServing.getAsBoolean()) return;
        if (!syncInFlight.compareAndSet(false, true)) return;
        try {
            syncOnce();
        } catch (RuntimeException failure) {
            Log.w(TAG, "Headless widget sync failed: " + failure.getMessage());
        } finally {
            syncInFlight.set(false);
        }
    }

    public SyncReport syncOnce() {
        if (!isServing.getAsBoolean()) {
            return new SyncReport(false, false, false, false, false);
        }
        JSONObject calendarJson = getJson("/api/lifeops/calendar/feed");
        JSONObject remindersJson = getJson("/api/alpha/reminders");
        JSONObject notesJson = getJson("/api/notes/state");
        JSONObject clockJson = getJson("/api/alpha/clock");
        JSONObject slackJson = getJson("/api/slack/accounts");
        JSONObject telegramJson = getJson("/api/telegram/account/chats?limit=20");
        JSONObject signalJson = getJson("/api/signal/account/chats?limit=20");
        JSONObject notificationsJson = getJson("/api/notifications?nativeTransport=true&limit=30");

        boolean dayUpdated = updateDayWidget(calendarJson, remindersJson);
        boolean briefUpdated = updateBriefWidget(notesJson, remindersJson);
        boolean commsUpdated = updateCommsWidget(slackJson, telegramJson, signalJson);
        boolean mailUpdated = updateMailWidget(notificationsJson);
        boolean clockUpdated = updateClockWidget(clockJson);
        return new SyncReport(dayUpdated, briefUpdated, commsUpdated, mailUpdated, clockUpdated);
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

    private boolean updateCommsWidget(JSONObject slackJson, JSONObject telegramJson, JSONObject signalJson) {
        int smsUnread = Math.max(0, unreadSmsCounter.getAsInt());
        if (slackJson == null && telegramJson == null && signalJson == null && smsUnread == 0) {
            return false;
        }
        ChannelSummary tg = parseChatList(telegramJson, "Telegram");
        ChannelSummary sig = parseChatList(signalJson, "Signal");
        int slackWorkspaces = countSlackAccounts(slackJson);

        int totalUnread = smsUnread + tg.unreadCount() + sig.unreadCount();
        List<String> connected = new ArrayList<>();
        if (smsUnread > 0) connected.add("Messages (" + smsUnread + ")");
        if (tg.available()) connected.add("Telegram");
        if (sig.available()) connected.add("Signal");
        if (slackWorkspaces > 0) connected.add("Slack");

        String headline;
        if (totalUnread > 0) {
            String latest = !tg.latestTitle().isEmpty() ? tg.latestTitle() : sig.latestTitle();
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

    private boolean updateMailWidget(JSONObject notificationsJson) {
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

    private static int countSlackAccounts(JSONObject slackJson) {
        if (slackJson == null) return 0;
        JSONArray accounts = extractArray(slackJson, "accounts", "workspaces");
        return accounts == null ? 0 : accounts.length();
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

// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
// spec/app/inbox/access.md, "Every deed needs reading, and sending or changing needs its own consent besides"
package ai.alphacompute.alphaphone.headless;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.InboxNoticeDelivery;
import ai.alphacompute.alphaphone.widget.AlphaBriefWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaClockWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaCommsWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaCommsWidgetProvider.Source;
import ai.alphacompute.alphaphone.widget.AlphaDayWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaMailWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaWidgetTheme;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.plugins.messages.MmsPdu;
import ai.eliza.plugins.signin.CloudRequestPolicy;
import ai.eliza.plugins.signin.CloudRequests;
import ai.eliza.plugins.signin.DeviceCustody;
import ai.eliza.plugins.signin.LargeBodyGrant;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.database.Cursor;
import android.provider.Telephony;
import android.util.Log;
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
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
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
        "google.gmail.drafts"
    );
    private static final int MAX_SLACK_ACCOUNTS = 5;
    private static final int UNREAD_LIMIT = 999;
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
        default boolean current() { return true; }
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
    private final Supplier<CloudRequester> cloudRequester;
    private final BooleanSupplier isServing;
    private final Supplier<MessageCount> unreadMessages;
    private final LongSupplier clockMs;
    private final AtomicBoolean started = new AtomicBoolean(false);
    private static final SyncReport NO_UPDATES = new SyncReport(false, false, false, false, false);
    private final AtomicBoolean clockQueued = new AtomicBoolean(false);
    private Agenda pendingAgenda;
    private volatile long briefRevision;
    private volatile long clockRevision;
    private volatile long dayRevision;
    private final AtomicBoolean commsQueued = new AtomicBoolean(false);
    private final EnumSet<Source> displayedSources = EnumSet.noneOf(Source.class);
    private volatile long commsRevision;
    private final AtomicBoolean syncQueued = new AtomicBoolean(false);
    private volatile long revision;
    private volatile long mailRevision;
    private String displayedMailGrant;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "AlphaHeadlessWidgetSync");
        thread.setDaemon(true);
        return thread;
    });

    private AutoCloseable readySub;
    private AutoCloseable mailChangeSub;
    private ScheduledFuture<?> periodicTask;
    private ScheduledFuture<?> timerDeadline;

    public static AlphaHeadlessWidgetSync shared(Context context) {
        AlphaHeadlessWidgetSync existing = instance;
        if (existing != null) return existing;
        synchronized (INSTANCE_LOCK) {
            if (instance == null) {
                Context appCtx = context.getApplicationContext();
                instance = new AlphaHeadlessWidgetSync(
                    appCtx,
                    AlphaHeadlessWidgetSync::defaultAgentRequest,
                    () -> AlphaAgentService.servingSession(appCtx) != null,
                    () -> readUnreadMessages(appCtx),
                    System::currentTimeMillis,
                    new DefaultCloudRequester(appCtx)
                );
            }
            return instance;
        }
    }

    AlphaHeadlessWidgetSync(
        Context appContext,
        AgentRequester requester,
        BooleanSupplier isServing,
        Supplier<MessageCount> unreadMessages,
        LongSupplier clockMs
    ) {
        this(appContext, requester, null, isServing, unreadMessages, clockMs);
    }

    AlphaHeadlessWidgetSync(
        Context appContext,
        AgentRequester requester,
        CloudRequester cloudRequester,
        BooleanSupplier isServing,
        Supplier<MessageCount> unreadMessages,
        LongSupplier clockMs
    ) {
        this(appContext, requester, isServing, unreadMessages, clockMs, () -> cloudRequester);
    }

    private AlphaHeadlessWidgetSync(
        Context appContext,
        AgentRequester requester,
        BooleanSupplier isServing,
        Supplier<MessageCount> unreadMessages,
        LongSupplier clockMs,
        Supplier<CloudRequester> cloudRequester
    ) {
        this.appContext = appContext.getApplicationContext();
        this.requester = requester;
        this.cloudRequester = cloudRequester;
        this.isServing = isServing;
        this.unreadMessages = unreadMessages;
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
            () -> syncOnceSafe(null),
            15_000L,
            SYNC_INTERVAL_MS,
            TimeUnit.MILLISECONDS
        );
    }

    public void custodyChanged() {
        synchronized (AlphaWidgetTheme.PUBLICATION) {
            clearTimerDeadline();
            revision++;
            displayedSources.clear();
            mailRevision++;
            displayedMailGrant = null;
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

    // spec/agent/index.md, "Only a complete, current mailbox read can declare the Inbox empty"
    public void mailDisconnected(String grantId) {
        synchronized (AlphaWidgetTheme.PUBLICATION) {
            mailRevision++;
            if (displayedMailGrant != null && !displayedMailGrant.equals(grantId)) return;
            displayedMailGrant = null;
            try {
                AlphaMailWidgetProvider.showUnavailable(appContext);
            } catch (RuntimeException unavailable) {
                Log.w(TAG, "Widget host unavailable while retiring mail");
            }
        }
    }

    public void stop() {
        if (!started.compareAndSet(true, false)) return;
        synchronized (AlphaWidgetTheme.PUBLICATION) {
            clearTimerDeadline();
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

    // spec/app/home/cards.md, "Story: See my running timer first"
    public static void onTimerChange(long epoch) {
        var sync = instance;
        if (sync != null && sync.started.get()) sync.timerChanged(epoch);
    }

    void timerChanged(long epoch) {
        synchronized (AlphaWidgetTheme.PUBLICATION) {
            if (epoch != AgentService.channel().policy().servingEpoch()) return;
            retireClock();
        }
        queueSync(AlphaClockWidgetProvider.class, clockQueued);
    }

    private void retireClock() {
        clockRevision++;
        clearTimerDeadline();
        try {
            AlphaClockWidgetProvider.retireTimer(appContext);
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "Widget host unavailable while retiring Clock");
        }
    }

    // spec/app/home/cards.md, "Story: Open my day from a card"
    public void localTimeChanged() {
        synchronized (AlphaWidgetTheme.PUBLICATION) {
            retireClock();
            queueSync(AlphaClockWidgetProvider.class, clockQueued);
            retireAgenda(Agenda.DAY);
        }
    }

    // spec/agent/index.md, "Day, Brief and Comms show only current results and distinguish incomplete reads from an empty list"
    public enum Agenda {
        DAY, BRIEF, BOTH;

        boolean includes(Class<? extends AppWidgetProvider> provider) {
            return (provider == AlphaDayWidgetProvider.class && this != BRIEF)
                || (provider == AlphaBriefWidgetProvider.class && this != DAY);
        }
    }

    public static void onAgendaChange(Agenda target, long epoch) {
        var sync = instance;
        if (sync != null && sync.started.get()) sync.agendaChanged(target, epoch);
    }

    void agendaChanged(Agenda target, long epoch) {
        synchronized (AlphaWidgetTheme.PUBLICATION) {
            if (epoch == AgentService.channel().policy().servingEpoch()) retireAgenda(target);
        }
    }

    private void retireAgenda(Agenda target) {
        if (target.includes(AlphaDayWidgetProvider.class)) {
            dayRevision++;
            try {
                AlphaDayWidgetProvider.updateSummary(appContext, null, null);
            } catch (RuntimeException unavailable) {
                Log.w(TAG, "Widget host unavailable while retiring Day");
            }
        }
        if (target.includes(AlphaBriefWidgetProvider.class)) {
            briefRevision++;
            try {
                AlphaBriefWidgetProvider.updateSummary(appContext, null, null);
            } catch (RuntimeException unavailable) {
                Log.w(TAG, "Widget host unavailable while retiring Brief");
            }
        }
        if (!started.get()) return;
        if (pendingAgenda != null) {
            if (pendingAgenda != target) pendingAgenda = Agenda.BOTH;
            return;
        }
        pendingAgenda = target;
        scheduler.execute(() -> {
            Agenda wanted;
            synchronized (AlphaWidgetTheme.PUBLICATION) {
                wanted = pendingAgenda;
                pendingAgenda = null;
            }
            syncOnceSafe(wanted::includes);
        });
    }

    // spec/app/home/cards.md, "Story: Open my day from a card"
    public static void onCommsChange(Source source, long epoch) {
        var sync = instance;
        if (sync != null && sync.started.get()) sync.commsChanged(source, epoch);
    }

    void commsChanged(Source source, long epoch) {
        synchronized (AlphaWidgetTheme.PUBLICATION) {
            if (epoch != AgentService.channel().policy().servingEpoch()) return;
            commsRevision++;
            if (displayedSources.contains(source)) {
                displayedSources.clear();
                try {
                    AlphaCommsWidgetProvider.updateSummary(appContext, null, null, 0, null);
                } catch (RuntimeException unavailable) {
                    Log.w(TAG, "Widget host unavailable while retiring Comms");
                }
            }
        }
        queueSync(AlphaCommsWidgetProvider.class, commsQueued);
    }

    public void triggerSyncAsync() {
        queueSync(null, syncQueued);
    }

    private void queueSync(Class<? extends AppWidgetProvider> only, AtomicBoolean queued) {
        if (!started.get() || !queued.compareAndSet(false, true)) return;
        scheduler.execute(() -> {
            queued.set(false);
            syncOnceSafe(only == null ? null : only::equals);
        });
    }

    private void syncOnceSafe(Predicate<Class<? extends AppWidgetProvider>> only) {
        if (!started.get()) return;
        try {
            var manager = AppWidgetManager.getInstance(appContext);
            if (manager == null) return;
            syncOnce(provider -> {
                if (only != null && !only.test(provider)) return false;
                int[] ids = manager.getAppWidgetIds(new ComponentName(appContext, provider));
                return ids != null && ids.length > 0;
            });
        } catch (RuntimeException failure) {
            Log.w(TAG, "Headless widget sync failed");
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
        if (comms) AlphaCommsWidgetProvider.retireRevokedMessages(appContext);
        long requested = revision;
        long epoch = AgentService.channel().policy().servingEpoch();
        if (!isServing.getAsBoolean()) return NO_UPDATES;
        long requestedDay = dayRevision;
        long requestedBrief = briefRevision;
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = Instant.ofEpochMilli(clockMs.getAsLong()).atZone(zone).toLocalDate();
        JSONObject calendarJson = day ? getJson(calendarFeed(today, zone)) : null;
        JSONObject remindersJson = day || brief ? getJson("/api/alpha/reminders") : null;
        JSONObject notesJson = brief ? getJson("/api/notes/state") : null;
        long requestedClock = clockRevision;
        JSONObject clockJson = clock ? getJson("/api/alpha/clock") : null;
        long requestedComms = commsRevision;
        ChannelSummary slackSummary = comms ? fetchSlackSummary(getJson("/api/slack/accounts")) : null;
        JSONObject telegramJson = comms ? getJson("/api/telegram/account/chats?limit=20") : null;
        JSONObject signalJson = comms ? getJson("/api/signal/account/chats?limit=20") : null;
        long requestedMail = mailRevision;
        CloudRequester mailbox = mail && revision == requested ? bindMailbox() : null;
        MailSummary cloudMail = mailbox == null ? null : fetchCloudMailSummary(mailbox, requested, requestedMail);

        MessageCount messages = comms ? unreadMessages.get() : null;
        ItemSummary reminders = day || brief ? parseItems(remindersJson, true) : null;
        if (!isServing.getAsBoolean()) {
            if (comms) AlphaCommsWidgetProvider.retireRevokedMessages(appContext);
            return NO_UPDATES;
        }
        if (cloudMail != null && !mailbox.current()) cloudMail = null;
        synchronized (AlphaWidgetTheme.PUBLICATION) {
            if (revision != requested || AgentService.channel().policy().servingEpoch() != epoch) return NO_UPDATES;
            return new SyncReport(
                day && requestedDay == dayRevision && updateDayWidget(calendarJson, reminders, today, zone),
                brief && requestedBrief == briefRevision && updateBriefWidget(notesJson, reminders),
                comms && requestedComms == commsRevision && updateCommsWidget(slackSummary, telegramJson, signalJson, messages),
                mail && requestedMail == mailRevision && updateMailWidget(cloudMail),
                clock && requestedClock == clockRevision && updateClockWidget(clockJson)
            );
        }
    }

    static String calendarFeed(LocalDate today, ZoneId zone) {
        return "/api/lifeops/calendar/feed?timeMin=" + encodeQueryValue(today.atStartOfDay(zone).toInstant().toString())
            + "&timeMax=" + encodeQueryValue(today.plusDays(2).atStartOfDay(zone).toInstant().toString())
            + "&timeZone=" + encodeQueryValue(zone.getId());
    }

    private boolean updateDayWidget(JSONObject calendarJson, ItemSummary reminders, LocalDate day, ZoneId zone) {
        long now = clockMs.getAsLong();
        if (!zone.equals(ZoneId.systemDefault()) || !day.equals(Instant.ofEpochMilli(now).atZone(zone).toLocalDate())) {
            retireAgenda(Agenda.DAY);
            return false;
        }
        CalendarSummary calendar = readCalendar(calendarJson, now, zone);
        EventSummary next = calendar.next();
        boolean complete = calendar.complete() && reminders.complete();
        String title;
        String subtitle;
        if (next != null) {
            title = next.title();
            subtitle = next.timeLabel();
            if (reminders.count() > 0) subtitle += " - " + reminders.countLabel("reminder");
        } else if (reminders.count() > 0) {
            title = reminders.title();
            subtitle = reminders.countLabel("reminder");
        } else if (complete) {
            title = "Clear schedule today";
            subtitle = "No upcoming events or reminders";
        } else {
            title = null;
            subtitle = null;
        }
        String display = next != null || reminders.count() > 0 ? subtitle : null;
        if (!complete) {
            String missing = calendar.complete() ? "Reminders unavailable"
                : reminders.complete() ? "Calendar incomplete" : "Schedule incomplete";
            subtitle = subtitle == null ? missing : subtitle + " - " + missing;
        }
        AlphaDayWidgetProvider.updateSummary(appContext, title, subtitle, display);
        return true;
    }

    private boolean updateBriefWidget(JSONObject notesJson, ItemSummary reminders) {
        ItemSummary notes = parseItems(notesJson, false);
        boolean complete = notes.complete() && reminders.complete();
        String summary = !reminders.title().isEmpty() ? reminders.title() : notes.title();
        List<String> details = new ArrayList<>();
        if (notes.count() > 0) details.add(notes.countLabel("note"));
        if (reminders.count() > 0) details.add(reminders.countLabel("reminder"));
        String display = String.join(" · ", details);
        if (!complete) {
            details.add(notes.complete() ? "Reminders unavailable"
                : reminders.complete() ? "Notes unavailable" : "Sources unavailable");
        } else if (details.isEmpty()) {
            details.add("All caught up on notes and reminders");
        }
        boolean anyRead = notes.complete() || reminders.complete() || notes.count() > 0 || reminders.count() > 0;
        String status = complete ? "Synced" : anyRead ? "Partial" : "Unavailable";
        AlphaBriefWidgetProvider.updateSummary(appContext, summary.isEmpty() && complete ? "Your daily brief" : summary,
            String.join(" - ", details), status, display);
        return true;
    }

    private static String unreadLabel(long count) {
        return count > UNREAD_LIMIT ? UNREAD_LIMIT + "+" : Long.toString(count);
    }

    private boolean updateCommsWidget(ChannelSummary slack, JSONObject telegramJson, JSONObject signalJson, MessageCount messages) {
        ChannelSummary tg = parseChatList(telegramJson, "Telegram");
        ChannelSummary sig = parseChatList(signalJson, "Signal");
        if (!AlphaCommsWidgetProvider.canReadMessages(appContext)) messages = MessageCount.UNAVAILABLE;
        long local = messages.total();
        long unread = local + tg.unreadCount() + sig.unreadCount() + slack.unreadCount();
        int totalUnread = (int) Math.min(UNREAD_LIMIT, unread);
        Source source = null;
        List<String> connected = new ArrayList<>();
        if (messages.available()) connected.add(local > 0 ? "Messages (" + unreadLabel(local) + ")" : "Messages");
        displayedSources.clear();
        if (tg.available()) {
            displayedSources.add(Source.TELEGRAM);
            connected.add("Telegram");
        }
        if (sig.available()) {
            displayedSources.add(Source.SIGNAL);
            connected.add("Signal");
        }
        if (slack.available()) {
            displayedSources.add(Source.SLACK);
            connected.add("Slack");
        }
        boolean complete = unread <= UNREAD_LIMIT && messages.complete() && tg.complete() && sig.complete() && slack.complete();
        String headline = complete ? "All caught up" : null;
        if (totalUnread > 0) {
            String latest = !tg.latestTitle().isEmpty()
                ? tg.latestTitle()
                : (!sig.latestTitle().isEmpty() ? sig.latestTitle() : slack.latestTitle());
            headline = latest.isEmpty() ? "Messages" : latest;
            if (!latest.isEmpty()) {
                if (unread == tg.unreadCount()) source = Source.TELEGRAM;
                else if (unread == sig.unreadCount()) source = Source.SIGNAL;
                else if (unread == slack.unreadCount()) source = Source.SLACK;
            }
        }
        String status = connected.isEmpty() ? "Unavailable" : complete ? "Live" : "Partial";
        AlphaCommsWidgetProvider.updateSummary(appContext, headline, String.join(", ", connected), totalUnread, status, source, messages.available());
        return true;
    }

    private boolean updateMailWidget(MailSummary cloudMail) {
        displayedMailGrant = null;
        if (cloudMail == null) {
            AlphaMailWidgetProvider.showUnavailable(appContext);
        } else if (cloudMail.unreadCount() == 0) {
            AlphaMailWidgetProvider.updateSummary(appContext, "Inbox clear", "No unread mail", 0, "Synced");
        } else {
            AlphaMailWidgetProvider.updateSummary(
                appContext,
                cloudMail.latestSubject(),
                cloudMail.latestSender(),
                cloudMail.unreadCount(),
                cloudMail.more() ? "More results" : "Synced"
            );
        }
        displayedMailGrant = cloudMail == null ? null : cloudMail.grantId();
        return true;
    }

    private void clearTimerDeadline() {
        if (timerDeadline != null) timerDeadline.cancel(false);
        timerDeadline = null;
    }

    private boolean updateClockWidget(JSONObject clockJson) {
        clearTimerDeadline();
        String elapsed = null;
        JSONArray timers = extractArray(clockJson, "timers", "activeTimers");
        if (timers != null) {
            long now = clockMs.getAsLong();
            for (int i = 0; i < timers.length(); i++) {
                JSONObject timer = timers.optJSONObject(i);
                if (timer == null) continue;
                String state = firstNonBlank(timer, "status", "state").toLowerCase(Locale.ROOT);
                boolean ringing = "ringing".equals(state);
                boolean running = state.isEmpty() ? timer.optBoolean("running", false) : "running".equals(state);
                if (!running && !ringing) continue;
                String label = firstNonBlank(timer, "label", "title", "name");
                long remainingMs = timer.optLong("remainingMs", 0L);
                long endsAt = timer.optLong("endAtMs", timer.optLong("endsAtMs", timer.optLong("targetEpochMs", 0L)));
                if (endsAt > 0L) {
                    long untilEnd = endsAt - now;
                    remainingMs = remainingMs > 0L ? Math.min(remainingMs, untilEnd) : untilEnd;
                    if (untilEnd <= 0L && !ringing) {
                        if (elapsed == null) elapsed = label.isEmpty() ? "Timer" : label;
                        continue;
                    }
                }
                String durationText = ringing ? "Time's up" : formatDuration(remainingMs);
                AlphaClockWidgetProvider.updateSummary(appContext, durationText, label.isEmpty() ? "Timer" : label);
                if (started.get() && !ringing && remainingMs > 0L && remainingMs <= SYNC_INTERVAL_MS) {
                    timerDeadline = scheduler.schedule(
                        () -> queueSync(AlphaClockWidgetProvider.class, clockQueued), remainingMs, TimeUnit.MILLISECONDS);
                }
                return true;
            }
        }
        if (timers == null) AlphaClockWidgetProvider.showUnavailable(appContext);
        else AlphaClockWidgetProvider.updateSummary(appContext, elapsed == null ? null : "Time's up", elapsed);
        return true;
    }

    private JSONObject getJson(String path) {
        try {
            HttpReply reply = requester.request("GET", path, new byte[0], Map.of())
                .get(ENDPOINT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (reply == null || reply.status() < 200 || reply.status() >= 300 || reply.body() == null || reply.body().isBlank()) {
                return null;
            }
            JSONObject body = new JSONObject(reply.body());
            return !body.isNull("error") || Boolean.FALSE.equals(body.opt("success"))
                || "unavailable".equals(body.opt("state")) ? null : body;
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

    // spec/app/home/cards.md, "Cards open their own apps, including Signal, with Calendar for agenda, Inbox for mail and Workflows for the brief. Only agenda retries a failed calendar read"
    record MessageCount(Integer sms, Integer mms) {
        static final MessageCount UNAVAILABLE = new MessageCount(null, null);
        boolean available() { return sms != null || mms != null; }
        private long total() { return (sms == null ? 0L : sms) + (mms == null ? 0L : mms); }
        int count() { return (int) Math.min(total(), UNREAD_LIMIT); }
        boolean complete() { return sms != null && mms != null && total() <= UNREAD_LIMIT; }
    }

    static MessageCount readUnreadMessages(Context context) {
        if (!AlphaCommsWidgetProvider.canReadMessages(context)) return MessageCount.UNAVAILABLE;
        var read = new MessageCount(inboxCount(context, false), inboxCount(context, true));
        return AlphaCommsWidgetProvider.canReadMessages(context) ? read : MessageCount.UNAVAILABLE;
    }

    private static Integer inboxCount(Context context, boolean mms) {
        try (Cursor cursor = context.getContentResolver().query(
            mms ? Telephony.Mms.Inbox.CONTENT_URI : Telephony.Sms.Inbox.CONTENT_URI,
            new String[] { Telephony.Sms._ID },
            mms ? Telephony.Mms.READ + " = 0 AND " + Telephony.Mms.MESSAGE_TYPE + " IN (?, ?)" : Telephony.Sms.READ + " = 0",
            mms ? new String[] { Integer.toString(MmsPdu.NOTIFICATION_IND), Integer.toString(MmsPdu.RETRIEVE_CONF) } : null,
            null
        )) {
            if (cursor == null) return null;
            int count = cursor.getCount();
            return count >= 0 ? count : null;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private record EventSummary(String title, String timeLabel, long startMs) {}

    private record CalendarSummary(EventSummary next, boolean complete) {}

    private static boolean completePage(JSONObject json) {
        return (!json.has("state") || "complete".equals(json.opt("state")))
            && (!json.has("truncated") || Boolean.FALSE.equals(json.opt("truncated")))
            && json.isNull("nextPageToken") && firstNonBlank(json, "cursor", "nextCursor").isEmpty();
    }

    private static CalendarSummary readCalendar(JSONObject json, long nowMs, ZoneId zone) {
        JSONArray events = extractArray(json, "events", "items");
        if (events == null || json.has("state") && !"complete".equals(json.opt("state")) && !"partial".equals(json.opt("state"))) {
            return new CalendarSummary(null, false);
        }
        boolean complete = completePage(json);
        LocalDate today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate();
        DateTimeFormatter timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault());
        EventSummary best = null;
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.optJSONObject(i);
            if (event == null) {
                complete = false;
                continue;
            }
            String title = firstNonBlank(event, "title", "summary", "name");
            String rawStart = firstNonBlank(event, "startAt", "start", "startTime", "startEpochMs");
            boolean allDay = event.optBoolean("isAllDay") || rawStart.length() == 10;
            long start = eventTime(event, zone, allDay, "startAt", "start", "startTime", "startEpochMs");
            long end = eventTime(event, zone, allDay, "endAt", "end", "endTime", "endEpochMs");
            if (start <= 0L || end <= start && (end > 0L || !event.isNull("endAt"))) {
                complete = false;
                continue;
            }
            var local = Instant.ofEpochMilli(start).atZone(zone);
            LocalDate date = local.toLocalDate();
            if (end <= 0L) end = allDay ? local.plusDays(1).toInstant().toEpochMilli() : start + 3_600_000L;
            if (end <= nowMs || date.isAfter(today.plusDays(1))) continue;
            String time = allDay ? "All day" : start < nowMs ? "In progress" : local.format(timeFmt);
            if (date.isAfter(today)) time = "Tomorrow - " + time;
            if (best == null || start < best.startMs()) {
                best = new EventSummary(title.isEmpty() ? "Untitled event" : title, time, start);
            }
        }
        return new CalendarSummary(best, complete);
    }

    private record ItemSummary(int count, String title, boolean complete) {
        String countLabel(String noun) {
            return count + " " + noun + (count == 1 ? "" : "s");
        }
    }

    private static ItemSummary parseItems(JSONObject json, boolean reminders) {
        JSONArray items = reminders ? extractArray(json, "items", "reminders") : extractArray(json, "notes", "items");
        if (items == null) return new ItemSummary(0, "", false);
        boolean complete = completePage(json);
        int count = 0;
        String title = "";
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) {
                complete = false;
                continue;
            }
            if (item.optBoolean("deleted") || !item.isNull("deletedAt") && !item.optString("deletedAt").isEmpty()) continue;
            if (reminders && (item.optBoolean("completed") || "completed".equalsIgnoreCase(item.optString("status")))) continue;
            if (!reminders && item.optBoolean("trashed")) continue;
            String text = reminders ? firstNonBlank(item, "title", "text", "name") : firstNonBlank(item, "title", "preview", "body");
            if (text.isEmpty() && (reminders || !(item.opt("id") instanceof String))) {
                complete = false;
                continue;
            }
            count++;
            if (title.isEmpty()) title = text.isEmpty() ? "Untitled note" : text;
        }
        return new ItemSummary(count, title, complete);
    }

    private record ChannelSummary(boolean available, int unreadCount, String latestTitle, boolean complete) {
        static final ChannelSummary UNAVAILABLE = new ChannelSummary(false, 0, "", false);
    }

    private record MailSummary(String grantId, int unreadCount, String latestSubject, String latestSender, boolean more) {}

    private ChannelSummary fetchSlackSummary(JSONObject slackAccountsJson) {
        JSONArray accounts = extractArray(slackAccountsJson, "accounts", "workspaces");
        if (accounts == null || accounts.length() == 0) return ChannelSummary.UNAVAILABLE;
        long totalUnread = 0;
        String latestTitle = "";
        int read = 0;
        boolean complete = completePage(slackAccountsJson);
        for (int i = 0; i < Math.min(accounts.length(), MAX_SLACK_ACCOUNTS); i++) {
            String accountId = firstNonBlank(accounts.optJSONObject(i), "accountId", "id", "teamId");
            if (!isSafePathSegment(accountId)) continue;
            String path = "/api/slack/accounts/" + encodePathSegment(accountId) + "/conversations?section=all";
            JSONObject convJson = getJson(path);
            JSONArray conversations = extractArray(convJson, "conversations", "channels", "items");
            if (conversations == null) continue;
            read++;
            complete &= completePage(convJson);
            for (int j = 0; j < conversations.length(); j++) {
                JSONObject conv = conversations.optJSONObject(j);
                if (conv == null || !conv.optBoolean("counted", true)) {
                    complete = false;
                    continue;
                }
                if (conv.optBoolean("muted")) continue;
                int count = conv.optInt("unread", conv.optInt("unreadCount", -1));
                if (count < 0 || conv.optBoolean("unreadAtLeast")) complete = false;
                totalUnread += Math.max(0, count);
                if (count > 0 && latestTitle.isEmpty()) {
                    String title = firstNonBlank(conv, "title", "name");
                    if (!title.isEmpty()) latestTitle = "Slack: " + title;
                }
            }
        }
        return new ChannelSummary(read > 0, (int) Math.min(Integer.MAX_VALUE, totalUnread), latestTitle,
            complete && read == accounts.length());
    }

    private CloudRequester bindMailbox() {
        try {
            return cloudRequester.get();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private MailSummary fetchCloudMailSummary(CloudRequester mailbox, long requested, long requestedMail) {
        try {
            if (revision != requested || mailRevision != requestedMail || !mailbox.current()) return null;
            HttpReply accountsReply = mailbox.get(CLOUD_ACCOUNTS_PATH);
            if (accountsReply == null || accountsReply.status() < 200 || accountsReply.status() >= 300
                || accountsReply.body() == null || accountsReply.body().isBlank()) {
                return null;
            }
            String grantId = findMailGrantId(accountsReply.body());
            if (grantId == null) return null;
            String searchPath = CLOUD_GMAIL_SEARCH_PATH
                + "?grantId=" + encodeQueryValue(grantId)
                + "&query=" + encodeQueryValue("in:inbox is:unread")
                + "&maxResults=10";
            if (revision != requested || mailRevision != requestedMail || !mailbox.current()) return null;
            HttpReply searchReply = mailbox.get(searchPath);
            if (searchReply == null || searchReply.status() < 200 || searchReply.status() >= 300
                || searchReply.body() == null || searchReply.body().isBlank()) {
                return null;
            }
            return parseCloudMailSearch(grantId, searchReply.body());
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
                if (!obj.isNull("error") || Boolean.FALSE.equals(obj.opt("success"))) return null;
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
        if (account == null || !Boolean.TRUE.equals(account.opt("connected"))) return null;
        if (account.has("configured") && !Boolean.TRUE.equals(account.opt("configured"))) return null;
        if (account.has("provider") && !"google".equals(account.opt("provider"))) return null;
        if (account.has("side") && !"owner".equals(account.opt("side"))) return null;
        if (!(account.opt("connectionId") instanceof String grantId) || !grantId.matches("[A-Za-z0-9._:@+-]{1,256}")) return null;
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

    private static MailSummary parseCloudMailSearch(String grantId, String rawSearchJson) {
        if (rawSearchJson == null || rawSearchJson.isBlank()) return null;
        try {
            JSONObject root = new JSONObject(rawSearchJson.trim());
            if (!root.isNull("error") || Boolean.FALSE.equals(root.opt("success"))) return null;
            JSONArray messages = root.getJSONArray("messages");
            if (root.has("state") && !"complete".equals(root.opt("state")) && !"partial".equals(root.opt("state"))) return null;
            if (root.has("truncated") && !(root.opt("truncated") instanceof Boolean)) return null;
            for (String field : List.of("nextPageToken", "cursor", "nextCursor")) {
                if (!root.isNull(field) && (!(root.opt(field) instanceof String token) || token.isBlank())) return null;
            }
            boolean more = !completePage(root);
            int unreadCount = 0;
            String latestSubject = "";
            String latestSender = "";
            for (int i = 0; i < messages.length(); i++) {
                JSONObject msg = messages.getJSONObject(i);
                if (!(msg.opt("id") instanceof String id) || id.isBlank()) return null;
                if (!isUnreadCloudMessage(msg)) continue;
                unreadCount++;
                if (latestSubject.isEmpty()) {
                    String subject = msg.opt("subject") instanceof String text ? text.trim() : "";
                    latestSubject = subject.isEmpty() ? "(No subject)" : subject;
                    latestSender = formatSenderDisplay(msg.opt("from") instanceof String from ? from : "");
                }
            }
            if (unreadCount == 0 && more) return null;
            return new MailSummary(grantId, unreadCount, latestSubject, latestSender, more);
        } catch (JSONException malformed) {
            return null;
        }
    }

    private static boolean isUnreadCloudMessage(JSONObject msg) throws JSONException {
        if (msg.opt("isUnread") instanceof Boolean unread) return unread;
        if (msg.has("isUnread")) throw new JSONException("Invalid read state");
        JSONArray labels = msg.getJSONArray("labels");
        boolean unread = false;
        for (int i = 0; i < labels.length(); i++) {
            if (!(labels.opt(i) instanceof String label) || label.isBlank()) throw new JSONException("Invalid mail label");
            if ("UNREAD".equalsIgnoreCase(label)) unread = true;
        }
        return unread;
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

    private static final class DefaultCloudRequester implements Supplier<CloudRequester> {
        private final Context appContext;
        private volatile boolean initialized;
        private volatile CloudRequests cloudRequests;

        DefaultCloudRequester(Context appContext) {
            this.appContext = appContext.getApplicationContext();
        }

        @Override public CloudRequester get() {
            CloudRequests client = resolveClient();
            String origin = BuildConfig.CLOUD_API_ORIGIN;
            if (client == null || origin == null || origin.isBlank()) return null;
            var custody = DeviceCustody.cloud(appContext, origin);
            var authority = custody.mailAuthority();
            if (authority == null) return null;
            return new CloudRequester() {
                @Override public boolean current() {
                    try {
                        return authority.equals(custody.mailAuthority());
                    } catch (RuntimeException unavailable) {
                        return false;
                    }
                }

                @Override public HttpReply get(String path) {
                    var outcome = client.readMail(origin, custody, authority, path, Map.of("Accept", "application/json"));
                    if (!(outcome instanceof CloudRequests.Answered answered) || answered.body() == null) return null;
                    return new HttpReply(answered.status(), new String(answered.body(), StandardCharsets.UTF_8));
                }
            };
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
        JSONArray chats = extractArray(json, "chats", "conversations", "items");
        if (chats == null) return ChannelSummary.UNAVAILABLE;
        boolean complete = completePage(json);
        boolean signal = "Signal".equals(label);
        long computed = 0;
        String latest = "";
        for (int i = 0; i < chats.length(); i++) {
            JSONObject chat = chats.optJSONObject(i);
            int count = chat == null ? -1 : chat.optInt("unreadCount", chat.optInt("unread", -1));
            if (count < 0) {
                complete = false;
                continue;
            }
            if (signal && (chat.optBoolean("muted") || chat.optBoolean("archived"))) continue;
            computed += count;
            if (count > 0 && latest.isEmpty()) {
                String name = firstNonBlank(chat, "title", "name", "displayName");
                if (!name.isEmpty()) latest = label + ": " + name;
            }
        }
        int total = json.optInt("totalUnread", json.optInt("unread", -1));
        if (total < computed) {
            if (total >= 0) complete = false;
            total = (int) Math.min(Integer.MAX_VALUE, computed);
        }
        return new ChannelSummary(true, total, total > 0 ? latest : "", complete);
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
            if (!(obj.opt(key) instanceof String text)) continue;
            String value = text.trim();
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static long eventTime(JSONObject obj, ZoneId zone, boolean allDay, String... keys) {
        if (obj == null) return 0L;
        for (String key : keys) {
            Object raw = obj.opt(key);
            if (raw instanceof Number num) {
                long v = num.longValue();
                if (v > 0L) return v;
            } else if (raw instanceof String text && !text.isBlank()) {
                String trimmed = text.trim();
                if (allDay && trimmed.length() >= 10) {
                    try {
                        return LocalDate.parse(trimmed.substring(0, 10)).atStartOfDay(zone).toInstant().toEpochMilli();
                    } catch (java.time.DateTimeException invalid) {
                        return 0L;
                    }
                }
                try {
                    return Instant.parse(trimmed).toEpochMilli();
                } catch (RuntimeException notInstant) {
                    try {
                        return OffsetDateTime.parse(trimmed).toInstant().toEpochMilli();
                    } catch (RuntimeException ignored) {
                    }
                }
            } else if (raw instanceof JSONObject nested) {
                long nestedMs = eventTime(nested, zone, allDay, "dateTime", "iso", "epochMs");
                if (nestedMs > 0L) return nestedMs;
            }
        }
        return 0L;
    }

    private static String formatDuration(long remainingMs) {
        if (remainingMs <= 0L) return "Running";
        long totalSeconds = 1L + (remainingMs - 1L) / 1000L;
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

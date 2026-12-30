package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.ipc.requestPlatformCloud
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

object CalendarRemoteRoutes {
    const val REMINDER_DAYS = "/api/alpha/calendar/reminder-days"
    const val REOPEN_REMINDER = "/api/alpha/calendar/reopen-reminder"
    const val AGENT_CALENDAR_FEED = "/api/calendar/feed"
    const val AGENT_CALENDAR_LIST = "/api/calendar/calendars"
    const val AGENT_CALENDAR_EVENTS = "/api/calendar/events"

    const val CLOUD_GOOGLE_STATUS = "/api/v1/eliza/google/status"
    const val CLOUD_GOOGLE_ACCOUNTS = "/api/v1/eliza/google/accounts"
    const val CLOUD_GOOGLE_CALENDAR_FEED = "/api/v1/eliza/google/calendar/feed"

    const val ACTION_PLATFORM_BROKER = "ai.alphacompute.ipc.ACTION_PLATFORM_BROKER"
    const val MAX_BYTES = 2 * 1024 * 1024
}

data class CalendarRemoteSnapshot(
    val calendars: List<CalendarAccount> = emptyList(),
    val events: List<CalendarEvent> = emptyList(),
    val agentConnected: Boolean = false,
    val cloudConnected: Boolean = false,
    val cloudAccountEmail: String? = null,
    val incomplete: Boolean = false,
    val sourcesChecked: Boolean = true,
    val reminders: List<CalendarReminder> = emptyList(),
    val remindersIncomplete: Boolean = false,
)

data class CloudRequestFrame(
    val callId: String,
    val method: String,
    val path: String,
    val queryJson: String = "{}",
    val headersJson: String = """{"content-type":"application/json"}""",
    val bodyJson: String? = null,
)

data class CloudResponseFrame(
    val callId: String,
    val status: Int,
    val bodyJson: String,
    val errorCode: String? = null,
    val errorMessage: String? = null,
) {
    val isSuccess: Boolean
        get() = errorCode == null && status in 200..299
}

data class CloudGoogleAccountSummary(
    val grantId: String,
    val email: String?,
    val canReadCalendar: Boolean,
    val canWriteCalendar: Boolean,
)

interface CloudBrokerProbe {
    val isConnected: Boolean
    fun connect()
    fun connect(onConnected: () -> Unit, onDisconnected: () -> Unit = {}) {
        connect()
        if (isConnected) onConnected()
    }
    fun disconnect()
    suspend fun awaitReady(timeoutMs: Long = 2_500L): Boolean = isConnected
    suspend fun request(frame: CloudRequestFrame, timeoutMs: Long = 12_000L): CloudResponseFrame?
}

object NoOpCloudBrokerProbe : CloudBrokerProbe {
    override val isConnected: Boolean = false
    override fun connect() = Unit
    override fun disconnect() = Unit
    override suspend fun request(frame: CloudRequestFrame, timeoutMs: Long): CloudResponseFrame? = null
}

class AndroidCloudBrokerProbe(context: Context, private val isCurrent: () -> Boolean) : CloudBrokerProbe {
    private val appContext = context.applicationContext
    @Volatile
    private var remote: IBinder? = null
    @Volatile
    private var bound: Boolean = false
    @Volatile
    private var readySignal: CompletableDeferred<Boolean> = CompletableDeferred()
    @Volatile
    private var connection: ServiceConnection? = null
    @Volatile
    private var connectedListener: (() -> Unit)? = null
    @Volatile
    private var disconnectedListener: (() -> Unit)? = null

    override val isConnected: Boolean
        get() = isCurrent() && bound && remote?.isBinderAlive == true

    override fun connect() {
        connect(onConnected = {}, onDisconnected = {})
    }

    override fun connect(onConnected: () -> Unit, onDisconnected: () -> Unit) {
        if (!isCurrent() || !AlphaCrossAppIntents.hasTrustedCore(appContext)) return
        connectedListener = onConnected
        disconnectedListener = onDisconnected
        if (isConnected) {
            onConnected()
            return
        }
        if (connection != null) return
        readySignal = CompletableDeferred()
        val intent = Intent(CalendarRemoteRoutes.ACTION_PLATFORM_BROKER).apply {
            setPackage(AlphaBinderContract.CORE_PACKAGE)
        }
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (connection !== this || !isCurrent()) return
                remote = service
                readySignal.complete(service != null)
                if (service != null) {
                    connectedListener?.invoke()
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (connection !== this) return
                remote = null
                readySignal.complete(false)
                readySignal = CompletableDeferred()
                disconnectedListener?.invoke()
            }

            override fun onBindingDied(name: ComponentName?) {
                if (connection !== this) return
                val listener = connectedListener
                val disconnected = disconnectedListener
                disconnect()
                disconnected?.invoke()
                if (listener != null && disconnected != null) connect(listener, disconnected)
            }

            override fun onNullBinding(name: ComponentName?) {
                if (connection !== this) return
                val disconnected = disconnectedListener
                disconnect()
                disconnected?.invoke()
            }
        }
        val ok = runCatching {
            appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (ok) {
            connection = conn
            bound = true
        } else {
            readySignal.complete(false)
            runCatching { appContext.unbindService(conn) }
        }
    }

    override fun disconnect() {
        val conn = connection
        if (bound && conn != null) {
            runCatching { appContext.unbindService(conn) }
        }
        remote = null
        bound = false
        connection = null
        connectedListener = null
        disconnectedListener = null
        readySignal.complete(false)
    }

    internal fun connectIfNeeded() {
        if (!bound) connect()
    }

    override suspend fun awaitReady(timeoutMs: Long): Boolean {
        if (isConnected) return true
        if (!bound) return false
        return withTimeoutOrNull(timeoutMs) { readySignal.await() } == true && isConnected
    }

    override suspend fun request(frame: CloudRequestFrame, timeoutMs: Long): CloudResponseFrame? {
        if (!isConnected && !awaitReady()) return null
        val binding = connection ?: return null
        val binder = remote ?: return null
        val request = BrokerRequestFrame(frame.callId, frame.method, frame.path, frame.bodyJson, frame.headersJson)
        val response = request.requestPlatformCloud(
            binder, frame.queryJson, timeoutMs, CalendarRemoteRoutes.MAX_BYTES,
        ) { connection === binding && remote === binder && isConnected } ?: return null
        return CloudResponseFrame(
            response.callId, response.status, response.bodyJson, response.errorCode, response.errorMessage,
        )
    }
}

interface CalendarRemoteSyncClient {
    fun connect()
    fun connect(onRemoteReady: () -> Unit) {
        connect()
    }
    fun disconnect()
    suspend fun awaitConnected(timeoutMs: Long = 2_500L): Boolean = true
    suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId): CalendarRemoteSnapshot
    suspend fun reopenReminder(review: CalendarReopen): Boolean = false
    suspend fun createAgentEvent(event: CalendarEvent, zone: ZoneId): CalendarEvent? = null
    suspend fun updateAgentEvent(event: CalendarEvent, zone: ZoneId): CalendarEvent? = null
    suspend fun deleteAgentEvent(eventId: String): Boolean = false
    suspend fun deleteAgentEvent(event: CalendarEvent): Boolean = deleteAgentEvent(event.eventId)
}

object NoOpCalendarRemoteSyncClient : CalendarRemoteSyncClient {
    override fun connect() = Unit
    override fun disconnect() = Unit
    override suspend fun fetchRemoteSnapshot(
        windowStartMs: Long,
        windowEndMs: Long,
        zone: ZoneId,
    ): CalendarRemoteSnapshot = CalendarRemoteSnapshot()
}

class BinderCalendarRemoteSyncClient(
    private val agentProbe: BinderBrokerProbe,
    private val cloudProbe: CloudBrokerProbe = NoOpCloudBrokerProbe,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : CalendarRemoteSyncClient {
    @Volatile
    private var agentLive: Boolean = false
    @Volatile
    private var readySignal: CompletableDeferred<Boolean> = CompletableDeferred()

    override fun connect() {
        connect(onRemoteReady = {})
    }

    override fun connect(onRemoteReady: () -> Unit) {
        if (readySignal.isCompleted && !agentLive && !agentProbe.isConnected && !cloudProbe.isConnected) {
            readySignal = CompletableDeferred()
        }
        runCatching {
            agentProbe.tryBind(
                onConnected = {
                    agentLive = true
                    readySignal.complete(true)
                    onRemoteReady()
                },
                onDisconnected = { agentLive = false },
            )
        }
        runCatching {
            cloudProbe.connect(
                onConnected = {
                    readySignal.complete(true)
                    onRemoteReady()
                },
                onDisconnected = {},
            )
        }
    }

    override suspend fun awaitConnected(timeoutMs: Long): Boolean {
        if (agentLive || agentProbe.isConnected || cloudProbe.isConnected) return true
        val clamped = timeoutMs.coerceAtLeast(0L)
        if (clamped == 0L) return false
        connect()
        if (agentLive || agentProbe.isConnected || cloudProbe.isConnected) return true
        val signal = readySignal
        val connected = withTimeoutOrNull(clamped) { signal.await() } == true
        return connected || agentLive || agentProbe.isConnected || cloudProbe.isConnected
    }

    override fun disconnect() {
        agentLive = false
        readySignal.complete(false)
        readySignal = CompletableDeferred()
        runCatching { agentProbe.unbind() }
        runCatching { cloudProbe.disconnect() }
    }

    private suspend fun <T> brokerCall(block: suspend () -> T): T? {
        currentCoroutineContext().ensureActive()
        return try {
            block().also { currentCoroutineContext().ensureActive() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private data class CloudSnapshotPart(
        val ready: Boolean,
        val connected: Boolean = false,
        val email: String? = null,
        val incomplete: Boolean = false,
        val feeds: List<Pair<CloudGoogleAccountSummary, CalendarSyncJsonParser.Feed>> = emptyList(),
    )

    private data class RemoteFetchBatch(
        val reminders: List<CalendarReminder>?,
        val feedResp: ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame?,
        val calResp: ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame?,
        val cloud: CloudSnapshotPart,
    )

    override suspend fun fetchRemoteSnapshot(
        windowStartMs: Long,
        windowEndMs: Long,
        zone: ZoneId,
    ): CalendarRemoteSnapshot {
        val timeMin = Instant.ofEpochMilli(windowStartMs).toString()
        val timeMax = Instant.ofEpochMilli(windowEndMs).toString()
        val agentActive = agentLive || agentProbe.isConnected
        val from = Instant.ofEpochMilli(windowStartMs).atZone(zone).toLocalDate()
        val until = Instant.ofEpochMilli(windowEndMs).atZone(zone).toLocalDate()
        val days = if (agentActive) CalendarReminderDays.path(from, until) else null
        val encodedMin = urlEncode(timeMin)
        val encodedMax = urlEncode(timeMax)
        val encodedTz = urlEncode(zone.id)

        val batch = coroutineScope {
            fun <T> launchCall(block: suspend () -> T): Deferred<T> {
                val job = async(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        block()
                    } catch (cancelled: CancellationException) {
                        this@coroutineScope.cancel(cancelled)
                        throw cancelled
                    }
                }
                if (job.isCancelled) coroutineContext.ensureActive()
                return job
            }

            val remindersJob = if (days != null) {
                launchCall {
                    brokerCall {
                        agentProbe.request(BrokerRequestFrame(nextCallId("cal-days"), "GET", days))
                    }?.takeIf { it.status == 200 && it.isSuccess && it.errorMessage == null }
                        ?.let { CalendarReminderDays.read(it.bodyJson, from, until) }
                }
            } else null

            val feedJob = if (agentActive) {
                launchCall {
                    brokerCall {
                        agentProbe.request(
                            BrokerRequestFrame(
                                callId = nextCallId("cal-feed"),
                                method = "GET",
                                path = "${CalendarRemoteRoutes.AGENT_CALENDAR_FEED}?timeMin=$encodedMin&timeMax=$encodedMax&timeZone=$encodedTz",
                            ),
                        )
                    }
                }
            } else null

            val calJob = if (agentActive) {
                launchCall {
                    brokerCall {
                        agentProbe.request(
                            BrokerRequestFrame(
                                callId = nextCallId("cal-list"),
                                method = "GET",
                                path = CalendarRemoteRoutes.AGENT_CALENDAR_LIST,
                            ),
                        )
                    }
                }
            } else null

            val cloudJob = launchCall {
                if (cloudProbe === NoOpCloudBrokerProbe) {
                    val checked = agentProbe.isConnected && agentProbe.ownerSession.value?.calendarDeviceOnly == true
                    return@launchCall CloudSnapshotPart(ready = checked)
                }
                if (!cloudProbe.isConnected && !cloudProbe.awaitReady()) {
                    return@launchCall CloudSnapshotPart(ready = false, incomplete = true)
                }
                val accountsResp = brokerCall {
                    cloudProbe.request(
                        CloudRequestFrame(
                            callId = nextCallId("gcloud-accts"),
                            method = "GET",
                            path = CalendarRemoteRoutes.CLOUD_GOOGLE_ACCOUNTS,
                        ),
                    )
                }
                val accountResponse = if (accountsResp?.status == 404) {
                    brokerCall {
                        cloudProbe.request(
                            CloudRequestFrame(
                                callId = nextCallId("gcloud-status"),
                                method = "GET",
                                path = CalendarRemoteRoutes.CLOUD_GOOGLE_STATUS,
                            ),
                        )
                    }
                } else accountsResp
                val cloudAccounts = accountResponse?.takeIf { it.status == 200 && it.isSuccess && it.errorMessage == null }
                    ?.let { CalendarSyncJsonParser.readAccountList(it.bodyJson) }
                var cloudIncomplete = cloudAccounts == null
                var cloudConnected = false
                var cloudEmail: String? = null
                val feeds = mutableListOf<Pair<CloudGoogleAccountSummary, CalendarSyncJsonParser.Feed>>()
                val queryTargets = cloudAccounts.orEmpty().filter { it.canReadCalendar }.distinctBy { it.grantId }
                for (account in queryTargets) {
                    val queryParts = buildList {
                        if (account.grantId.isNotBlank()) {
                            add(""""grantId":"${BinderJsonCodec.escape(account.grantId)}"""")
                        }
                        add(""""calendarId":"primary"""")
                        add(""""timeMin":"${BinderJsonCodec.escape(timeMin)}"""")
                        add(""""timeMax":"${BinderJsonCodec.escape(timeMax)}"""")
                        add(""""timeZone":"${BinderJsonCodec.escape(zone.id)}"""")
                    }
                    val cloudQuery = queryParts.joinToString(prefix = "{", postfix = "}")
                    val cloudEventsResp = brokerCall {
                        cloudProbe.request(
                            CloudRequestFrame(
                                callId = nextCallId("gcloud-feed"),
                                method = "GET",
                                path = CalendarRemoteRoutes.CLOUD_GOOGLE_CALENDAR_FEED,
                                queryJson = cloudQuery,
                            ),
                        )
                    }
                    val feed = cloudEventsResp?.takeIf { it.isSuccess && it.errorMessage == null }
                        ?.let { CalendarSyncJsonParser.readFeed(it.bodyJson, account, it.status) }
                    if (feed == null || !feed.complete) cloudIncomplete = true
                    if (feed == null) continue
                    cloudConnected = true
                    if (cloudEmail == null) cloudEmail = account.email
                    feeds += account to feed
                }
                CloudSnapshotPart(
                    ready = true,
                    connected = cloudConnected,
                    email = cloudEmail,
                    incomplete = cloudIncomplete,
                    feeds = feeds,
                )
            }

            RemoteFetchBatch(
                reminders = remindersJob?.await(),
                feedResp = feedJob?.await(),
                calResp = calJob?.await(),
                cloud = cloudJob.await(),
            )
        }

        val calendars = mutableListOf<CalendarAccount>()
        val events = mutableListOf<CalendarEvent>()
        var agentConnected = false
        var incomplete = batch.cloud.incomplete
        val reminders = batch.reminders

        if (agentActive) {
            val feed = batch.feedResp?.takeIf { it.isSuccess && it.errorMessage == null }
                ?.let { CalendarSyncJsonParser.readFeed(it.bodyJson, status = it.status) }
            if (feed == null || !feed.complete) incomplete = true
            if (feed != null) {
                agentConnected = true
                events += feed.events
            }

            val parsedCals = batch.calResp?.takeIf { it.status == 200 && it.isSuccess && it.errorMessage == null }
                ?.let { CalendarSyncJsonParser.readCalendarList(it.bodyJson) }
            if (parsedCals == null) incomplete = true
            else calendars += dedupeCalendars(parsedCals)
            val writable = calendars.filter { it.writable }
            events.replaceAll { event ->
                val source = writable.singleOrNull {
                    event.calendarId == it.id && event.source == it.source && event.grantId == it.grantId &&
                        event.origin == it.origin
                }
                if (source != null && feed?.complete == true) event else event.copy(editable = false)
            }
        }

        val cloudReady = batch.cloud.ready
        if (cloudReady) {
            for ((account, feed) in batch.cloud.feeds) {
                val calAccountId = if (account.grantId.isNotBlank()) "google-${account.grantId}" else "google-primary"
                val represented = calendars.any {
                    it.source == CalendarSource.GOOGLE_CLOUD && if (account.grantId.isNotBlank()) {
                        it.grantId == account.grantId
                    } else {
                        it.id == calAccountId && it.grantId.isNullOrBlank() &&
                            it.accountName.equals(account.email ?: "Google", ignoreCase = true)
                    }
                }
                if (!represented) {
                    calendars += CalendarAccount(
                        id = calAccountId,
                        displayName = account.email?.takeIf { it.isNotBlank() } ?: "Google Calendar",
                        accountName = account.email?.takeIf { it.isNotBlank() } ?: "Google",
                        source = CalendarSource.GOOGLE_CLOUD,
                        writable = false,
                        isPrimary = false,
                        grantId = account.grantId.takeIf { it.isNotBlank() },
                    )
                }
                events += feed.events
            }
        }

        return CalendarRemoteSnapshot(
            calendars = calendars,
            events = events,
            agentConnected = agentConnected,
            cloudConnected = batch.cloud.connected,
            cloudAccountEmail = batch.cloud.email,
            incomplete = incomplete,
            sourcesChecked = agentConnected && cloudReady,
            reminders = reminders.orEmpty(),
            remindersIncomplete = reminders == null,
        )
    }

    // spec/app/calendar/reminderReopen.md, "Confirm submits only the same reviewed reminder once"
    override suspend fun reopenReminder(review: CalendarReopen): Boolean {
        val session = agentProbe.ownerSession.value ?: return false
        val probe = agentProbe.forSession(session)
        if (!probe.isConnected) return false
        val body = CalendarReminderDays.reopenRequest(review, nowMs()) ?: return false
        val frame = BrokerRequestFrame(nextCallId("cal-reopen"), "POST", CalendarRemoteRoutes.REOPEN_REMINDER, body.toString())
        val response = brokerCall { probe.request(frame) } ?: return false
        return response.callId == frame.callId && response.status == 200 && response.isSuccess &&
            response.errorMessage == null && response.bodyBytes == null &&
            CalendarReminderDays.reopened(response.bodyJson, body) && probe.isConnected
    }

    override suspend fun createAgentEvent(event: CalendarEvent, zone: ZoneId): CalendarEvent? {
        if (!agentLive && !agentProbe.isConnected) return null
        if (!event.canWriteRemote || event.repeating) return null
        val body = CalendarSyncJsonParser.buildCreateEventBody(event, zone)
        val response = brokerCall {
            agentProbe.request(
                BrokerRequestFrame(
                    callId = nextCallId("cal-create"),
                    method = "POST",
                    path = CalendarRemoteRoutes.AGENT_CALENDAR_EVENTS,
                    bodyJson = body,
                ),
            )
        }
        return CalendarMutation.CREATE.checked(response, event)
    }

    override suspend fun updateAgentEvent(event: CalendarEvent, zone: ZoneId): CalendarEvent? {
        if (!agentLive && !agentProbe.isConnected) return null
        if (!event.canWriteRemote || !event.supportsEditing) return null
        val expectedVersion = event.providerVersion?.takeIf { it.isNotBlank() } ?: return null
        val body = CalendarSyncJsonParser.buildUpdateEventBody(
            event = event,
            zone = zone,
            expectedProviderVersion = expectedVersion,
        )
        val encodedId = urlEncode(event.eventId)
        val response = brokerCall {
            agentProbe.request(
                BrokerRequestFrame(
                    callId = nextCallId("cal-patch"),
                    method = "PATCH",
                    path = "${CalendarRemoteRoutes.AGENT_CALENDAR_EVENTS}/$encodedId",
                    bodyJson = body,
                ),
            )
        }
        return CalendarMutation.EDIT.checked(response, event)
    }

    override suspend fun deleteAgentEvent(event: CalendarEvent): Boolean {
        if (!agentLive && !agentProbe.isConnected) return false
        if (!event.canWriteRemote || event.repeating) return false
        val expectedVersion = event.providerVersion?.takeIf { it.isNotBlank() } ?: return false
        val encodedId = urlEncode(event.eventId)
        val query = CalendarSyncJsonParser.buildDeleteEventQuery(
            event = event,
            expectedProviderVersion = expectedVersion,
        )
        val response = brokerCall {
            agentProbe.request(
                BrokerRequestFrame(
                    callId = nextCallId("cal-del"),
                    method = "DELETE",
                    path = "${CalendarRemoteRoutes.AGENT_CALENDAR_EVENTS}/$encodedId?$query",
                ),
            )
        }
        return event.deletion.checked(response, event) != null
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun nextCallId(prefix: String): String = "$prefix-${UUID.randomUUID().toString().take(8)}"
}

object CalendarSyncJsonParser {
    private val VALID_CANCELLATION_MODES = setOf(
        CalendarEvent.DEFAULT_CANCELLATION_MODE,
        CalendarEvent.DECLINE_CANCELLATION_MODE,
        CalendarEvent.REMOVE_COPY_CANCELLATION_MODE,
    )

    fun buildAgentEventBody(event: CalendarEvent, zone: ZoneId): String =
        buildCreateEventBody(event, zone)

    fun buildCreateEventBody(
        event: CalendarEvent,
        zone: ZoneId,
        idempotencyKey: String = CalendarMutation.CREATE.key(event, zone),
    ): String {
        val startIso = Instant.ofEpochMilli(event.startEpochMs).toString()
        val endIso = Instant.ofEpochMilli(event.endEpochMs).toString()
        val tz = if (event.isAllDay) "UTC" else zone.id
        val explicitCalendarId = explicitCalendarId(event)
        return buildString {
            append("""{"title":"""").append(BinderJsonCodec.escape(event.title)).append('"')
            append(""","description":"""").append(BinderJsonCodec.escape(event.description)).append('"')
            append(""","location":"""").append(BinderJsonCodec.escape(event.location)).append('"')
            append(""","startAt":"""").append(BinderJsonCodec.escape(startIso)).append('"')
            append(""","endAt":"""").append(BinderJsonCodec.escape(endIso)).append('"')
            append(""","isAllDay":""").append(event.isAllDay)
            append(""","timeZone":"""").append(BinderJsonCodec.escape(tz)).append('"')
            if (explicitCalendarId != null) {
                append(""","calendarId":"""").append(BinderJsonCodec.escape(explicitCalendarId)).append('"')
            }
            if (!event.grantId.isNullOrBlank()) {
                append(""","grantId":"""").append(BinderJsonCodec.escape(event.grantId)).append('"')
            }
            append(""","idempotencyKey":"""").append(BinderJsonCodec.escape(idempotencyKey)).append('"')
            append('}')
        }
    }

    fun buildUpdateEventBody(
        event: CalendarEvent,
        zone: ZoneId,
        expectedProviderVersion: String,
        idempotencyKey: String = CalendarMutation.EDIT.key(event, zone),
    ): String {
        val startIso = Instant.ofEpochMilli(event.startEpochMs).toString()
        val endIso = Instant.ofEpochMilli(event.endEpochMs).toString()
        val tz = if (event.isAllDay) "UTC" else zone.id
        val explicitCalendarId = explicitCalendarId(event)
        return buildString {
            append("""{"title":"""").append(BinderJsonCodec.escape(event.title)).append('"')
            append(""","notes":"""").append(BinderJsonCodec.escape(event.description)).append('"')
            append(""","location":"""").append(BinderJsonCodec.escape(event.location)).append('"')
            append(""","startAt":"""").append(BinderJsonCodec.escape(startIso)).append('"')
            append(""","endAt":"""").append(BinderJsonCodec.escape(endIso)).append('"')
            append(""","isAllDay":""").append(event.isAllDay)
            append(""","timeZone":"""").append(BinderJsonCodec.escape(tz)).append('"')
            if (explicitCalendarId != null) {
                append(""","calendarId":"""").append(BinderJsonCodec.escape(explicitCalendarId)).append('"')
            }
            if (!event.grantId.isNullOrBlank()) {
                append(""","grantId":"""").append(BinderJsonCodec.escape(event.grantId)).append('"')
            }
            append(""","expectedProviderVersion":"""").append(BinderJsonCodec.escape(expectedProviderVersion)).append('"')
            append(""","idempotencyKey":"""").append(BinderJsonCodec.escape(idempotencyKey)).append('"')
            append('}')
        }
    }

    fun buildDeleteEventQuery(
        event: CalendarEvent,
        expectedProviderVersion: String,
        idempotencyKey: String = event.deletion.key(event),
    ): String {
        val mode = event.cancellationMode.takeIf { it in VALID_CANCELLATION_MODES }
            ?: CalendarEvent.DEFAULT_CANCELLATION_MODE
        val params = mutableListOf(
            "expectedProviderVersion" to expectedProviderVersion,
            "idempotencyKey" to idempotencyKey,
            "cancellationMode" to mode,
            "notifyAttendees" to "false",
        )
        explicitCalendarId(event)?.let { params += "calendarId" to it }
        event.grantId?.takeIf { it.isNotBlank() }?.let { params += "grantId" to it }
        return params.joinToString("&") { (k, v) ->
            "${encodeQueryParam(k)}=${encodeQueryParam(v)}"
        }
    }

    private fun parseObject(json: String?): JSONObject? {
        if (json.isNullOrBlank()) return null
        return try {
            JSONObject(json)
        } catch (_: JSONException) {
            null
        }
    }

    private fun JSONObject.string(vararg names: String): String? =
        names.firstNotNullOfOrNull { (opt(it) as? String)?.takeIf(String::isNotBlank) }

    private fun JSONArray?.objects(): List<JSONObject> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optJSONObject(it) }
    }

    private fun JSONObject.calendarUid(): String? {
        val names = arrayOf("iCalUID", "iCalUId", "icalUid", "icsUid")
        return (string(*names) ?: optJSONObject("metadata")?.string(*names))?.trim()
    }

    private fun JSONObject.writable(): Boolean =
        (!has("readOnly") || opt("readOnly") == false) && (!has("writable") || opt("writable") == true) &&
            (!has("accessRole") || string("accessRole") in setOf("owner", "writer"))

    fun parseMutationEvent(json: String?): CalendarEvent? =
        parseObject(json)?.optJSONObject("event")?.let(::parseAgentEventObject)

    fun parseMutationId(json: String?): String? {
        val root = parseObject(json) ?: return null
        return if (root.has("event")) root.optJSONObject("event")?.string("id") else root.string("id")
    }

    private fun JSONObject.wholePage(): Boolean =
        isNull("error") && opt("state") !in setOf("partial", "unavailable", "failed", "error") &&
            (!has("truncated") || opt("truncated") == false) && isNull("nextPageToken")

    private fun JSONArray.checkedRows(): List<JSONObject>? {
        val rows = objects()
        return rows.takeIf { it.size == length() && it.all { row -> row.isNull("error") } }
    }

    fun parseAgentCalendars(json: String?): List<CalendarAccount> = readCalendarList(json).orEmpty()

    internal fun readCalendarList(json: String?): List<CalendarAccount>? {
        val root = parseObject(json)?.takeIf { it.wholePage() } ?: return null
        val rows = root.optJSONArray("calendars")?.checkedRows() ?: return null
        return rows.map { obj ->
            val id = obj.string("id", "calendarId") ?: return null
            val summary = obj.string("summary", "title", "name") ?: "Alpha Calendar"
            val account = obj.string("accountEmail", "email", "account", "provider") ?: "Alpha Agent"
            val provider = obj.string("provider")
            val grantId = obj.string("grantId")
            val origin = obj.calendarOrigin()
            val writable = origin != null && grantId != null && obj.has("accessRole") && obj.writable()
            val source = if (provider.equals("google", ignoreCase = true)) {
                CalendarSource.GOOGLE_CLOUD
            } else {
                CalendarSource.AGENT
            }
            CalendarAccount(
                id = id,
                displayName = summary,
                accountName = account,
                source = source,
                writable = writable,
                isPrimary = obj.opt("primary") == true,
                grantId = grantId ?: obj.string("connectionId"),
                origin = origin,
            )
        }
    }

    internal data class Feed(val events: List<CalendarEvent>, val complete: Boolean)

    internal fun readFeed(json: String, account: CloudGoogleAccountSummary? = null, status: Int = 200): Feed? {
        if (status != 200 && status != 206) return null
        val root = parseObject(json) ?: return null
        if (!root.isNull("error") || root.has("state") && root.string("state") !in setOf("complete", "partial")) return null
        val rows = root.optJSONArray("events") ?: (if (account != null) root.optJSONArray("items") else null)
            ?: return null
        val checked = rows.checkedRows() ?: return null
        val events = if (account == null) {
            checked.mapNotNull(::parseAgentEventObject)
        } else {
            fun validSource(source: JSONObject): Boolean {
                val grant = source.string("grantId", "connectionId")
                val calendar = source.string("calendarId")
                return (grant == null || grant == account.grantId) &&
                    (calendar == null || calendar == "primary" || calendar == account.email)
            }
            if (!validSource(root) || checked.any { !validSource(it) }) return null
            googleEvents(rows, account.email, account.grantId.takeIf { it.isNotBlank() })
        }
        if (events.size != rows.length()) return null
        return Feed(events, status == 200 && root.wholePage())
    }

    fun parseAgentFeed(json: String?): List<CalendarEvent> {
        if (json.isNullOrBlank()) return emptyList()
        return parseObject(json)?.optJSONArray("events").objects().mapNotNull(::parseAgentEventObject)
    }

    internal fun parseAgentEventObject(obj: JSONObject): CalendarEvent? {
        val id = obj.string("id") ?: return null
        val title = obj.string("title", "summary") ?: "Untitled event"
        val startRaw = obj.string("startAt") ?: return null
        val endRaw = obj.string("endAt") ?: startRaw
        val isAllDay = obj.opt("isAllDay") == true || (startRaw.length == 10 && !startRaw.contains('T'))
        val startMs = parseIsoEpochMs(startRaw, isAllDay) ?: return null
        val endMs = parseIsoEpochMs(endRaw, isAllDay)?.takeIf { it > startMs }
            ?: if (isAllDay) startMs + 86_400_000L else startMs + 3_600_000L
        val calId = obj.string("calendarId") ?: "agent-primary"
        val calSummary = obj.string("calendarSummary") ?: "Alpha Agent"
        val provider = obj.string("provider")
        val grantId = obj.string("grantId")
        val source = if (provider.equals("google", ignoreCase = true)) {
            CalendarSource.GOOGLE_CLOUD
        } else {
            CalendarSource.AGENT
        }
        val providerVersion = extractProviderVersion(obj)
        val cancellationMode = resolveCancellationMode(obj, provider)
        val origin = obj.calendarOrigin()
        val repeating = obj.string("recurringEventId", "seriesId") != null ||
            (!obj.isNull("recurrence") && obj.optJSONArray("recurrence")?.length() != 0)
        val editable = origin != null && grantId != null && providerVersion != null && !repeating && obj.writable() &&
            (origin.provider == "eliza" || googleRoleKnown(obj))
        return CalendarEvent(
            id = "agent-$id",
            eventId = id,
            calendarId = calId,
            calendarName = calSummary,
            source = source,
            title = title,
            description = obj.string("description").orEmpty(),
            location = obj.string("location").orEmpty(),
            startEpochMs = startMs,
            endEpochMs = endMs,
            isAllDay = isAllDay,
            editable = editable,
            providerVersion = providerVersion,
            grantId = grantId ?: obj.string("connectionId"),
            cancellationMode = cancellationMode,
            backedByAgent = true,
            conferenceUrl = extractConferenceUrl(obj),
            iCalUid = obj.calendarUid(),
            repeating = repeating,
            origin = origin,
        )
    }

    private fun extractConferenceUrl(obj: JSONObject): String? {
        for (key in listOf("hangoutLink", "conferenceLink", "conferenceUrl", "conferenceUri", "meetingUrl", "videoLink")) {
            CalendarMeetingLinkExtractor.sanitizeMeetingUrl(obj.string(key))?.let { return it }
        }
        val entries = obj.optJSONObject("conferenceData")?.optJSONArray("entryPoints").objects()
        for (entry in entries) {
            val type = entry.string("entryPointType")
            if (type == null || type.equals("video", ignoreCase = true)) {
                CalendarMeetingLinkExtractor.sanitizeMeetingUrl(entry.string("uri"))?.let { return it }
            }
        }
        return null
    }

    private fun extractProviderVersion(obj: JSONObject): String? =
        obj.optJSONObject("metadata")?.string("etag") ?: obj.string("providerVersion", "etag", "updatedAt")

    private fun googleRoleKnown(obj: JSONObject): Boolean {
        val organizer = obj.optJSONObject("organizer")
        if (organizer?.opt("self") == true) return true
        if (obj.optJSONArray("attendees").objects().singleOrNull { it.opt("self") == true } != null) return true
        val accountEmail = obj.string("accountEmail") ?: return false
        return organizer?.string("email")?.equals(accountEmail, ignoreCase = true) == true
    }

    private fun resolveCancellationMode(obj: JSONObject, provider: String?): String {
        obj.string("cancellationMode")?.takeIf { it in VALID_CANCELLATION_MODES }?.let { return it }
        if (provider.equals("google", ignoreCase = true)) {
            val organizerIsSelf = obj.optJSONObject("organizer")?.opt("self")
            val ownAttendee = obj.optJSONArray("attendees").objects().firstOrNull { it.opt("self") == true }
            if (organizerIsSelf == true || ownAttendee?.opt("organizer") == true) return CalendarEvent.DEFAULT_CANCELLATION_MODE
            if (ownAttendee != null || organizerIsSelf == false) return CalendarEvent.DECLINE_CANCELLATION_MODE
        }
        return CalendarEvent.DEFAULT_CANCELLATION_MODE
    }

    private fun explicitCalendarId(event: CalendarEvent): String? = wireCalendarId(event.calendarId, event.origin)

    internal fun wireCalendarId(calendarId: String, origin: CalendarOrigin?): String? {
        if (origin != null) return calendarId
        val clean = calendarId.trim().takeIf { it.isNotEmpty() } ?: return null
        return if (clean == "agent-primary" || clean == "local-primary" || clean == "google-primary") null else clean
    }

    private fun encodeQueryParam(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name()).replace("+", "%20")

    fun parseCloudGoogleAccounts(json: String?): List<CloudGoogleAccountSummary> = readAccountList(json).orEmpty()

    internal fun readAccountList(json: String?): List<CloudGoogleAccountSummary>? {
        if (json.isNullOrBlank()) return null
        val trimmed = json.trim()
        val rawObjects = if (trimmed.startsWith("[")) {
            try {
                JSONArray(trimmed).checkedRows() ?: return null
            } catch (_: JSONException) {
                return null
            }
        } else {
            val root = parseObject(trimmed)?.takeIf { it.wholePage() } ?: return null
            when {
                root.has("accounts") -> root.optJSONArray("accounts")?.checkedRows() ?: return null
                root.has("data") -> root.optJSONArray("data")?.checkedRows() ?: return null
                root.opt("connected") is Boolean -> listOf(root)
                else -> return null
            }
        }
        return rawObjects.mapNotNull { obj ->
            if (obj.has("connected") && obj.opt("connected") != true) return@mapNotNull null
            val email = obj.optJSONObject("identity")?.string("email", "accountEmail")
                ?: obj.string("email", "accountEmail")
            val grantId = obj.string("connectionId", "grantId", "id").orEmpty()
            if (obj.opt("connected") != true && email == null && grantId.isBlank()) return@mapNotNull null
            if (rawObjects.size > 1 && grantId.isBlank()) return@mapNotNull null
            val capabilities = obj.optJSONArray("grantedCapabilities")
            fun granted(capability: String): Boolean = capabilities != null &&
                (0 until capabilities.length()).any { capabilities.opt(it) == capability }
            val canRead = !obj.has("grantedCapabilities") || granted("google.calendar.read")
            val canWrite = granted("google.calendar.write")
            CloudGoogleAccountSummary(
                grantId = grantId,
                email = email,
                canReadCalendar = canRead,
                canWriteCalendar = canWrite,
            )
        }
    }

    fun parseGoogleCloudEvents(
        json: String?,
        accountEmail: String?,
        grantId: String? = null,
    ): List<CalendarEvent> {
        if (json.isNullOrBlank()) return emptyList()
        val root = parseObject(json) ?: return emptyList()
        return googleEvents(root.optJSONArray("events") ?: root.optJSONArray("items"), accountEmail, grantId)
    }

    private fun googleEvents(rows: JSONArray?, accountEmail: String?, grantId: String?): List<CalendarEvent> {
        val calName = accountEmail?.takeIf { it.isNotBlank() } ?: "Google Calendar"
        return rows.objects().mapNotNull { obj ->
            val id = obj.string("id", "externalId") ?: return@mapNotNull null
            val title = obj.string("summary", "title") ?: "Untitled event"
            val startRaw = obj.string("startAt") ?: obj.optJSONObject("start")?.string("dateTime", "date")
                ?: return@mapNotNull null
            val endRaw = obj.string("endAt") ?: obj.optJSONObject("end")?.string("dateTime", "date") ?: startRaw
            val isAllDay = obj.opt("isAllDay") == true || (startRaw.length == 10 && !startRaw.contains('T'))
            val startMs = parseIsoEpochMs(startRaw, isAllDay) ?: return@mapNotNull null
            val endMs = parseIsoEpochMs(endRaw, isAllDay)?.takeIf { it > startMs }
                ?: if (isAllDay) startMs + 86_400_000L else startMs + 3_600_000L
            CalendarEvent(
                id = "cloud-$id",
                eventId = id,
                calendarId = obj.string("calendarId") ?: "google-primary",
                calendarName = calName,
                source = CalendarSource.GOOGLE_CLOUD,
                title = title,
                description = obj.string("description").orEmpty(),
                location = obj.string("location").orEmpty(),
                startEpochMs = startMs,
                endEpochMs = endMs,
                isAllDay = isAllDay,
                editable = false,
                providerVersion = obj.string("etag", "providerVersion"),
                grantId = grantId ?: obj.string("grantId"),
                conferenceUrl = extractConferenceUrl(obj),
                iCalUid = obj.calendarUid(),
            )
        }
    }

    fun parseIsoEpochMs(raw: String, allDay: Boolean): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (allDay || (trimmed.length == 10 && !trimmed.contains('T'))) {
            val datePart = trimmed.take(10)
            return runCatching {
                LocalDate.parse(datePart).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            }.getOrNull()
        }
        return runCatching { Instant.parse(trimmed).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(trimmed).toInstant().toEpochMilli() }.getOrNull()
    }
}

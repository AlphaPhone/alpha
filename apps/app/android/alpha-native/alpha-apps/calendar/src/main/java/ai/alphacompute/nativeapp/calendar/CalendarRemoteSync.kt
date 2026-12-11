package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val SYNC_LOG_TAG = "AlphaCalendarSync"

object CalendarRemoteRoutes {
    const val AGENT_CALENDAR_FEED = "/api/lifeops/calendar/feed"
    const val AGENT_CALENDAR_LIST = "/api/lifeops/calendar/calendars"
    const val AGENT_CALENDAR_EVENTS = "/api/lifeops/calendar/events"

    const val CLOUD_GOOGLE_STATUS = "/api/v1/eliza/google/status"
    const val CLOUD_GOOGLE_ACCOUNTS = "/api/v1/eliza/google/accounts"
    const val CLOUD_GOOGLE_CALENDAR_FEED = "/api/v1/eliza/google/calendar/feed"

    const val ACTION_PLATFORM_BROKER = "ai.alphacompute.ipc.ACTION_PLATFORM_BROKER"
    const val PLATFORM_BROKER_DESCRIPTOR = "ai.alphacompute.ipc.IAlphaPlatformBroker"
    const val CLOUD_CALLBACK_DESCRIPTOR = "ai.alphacompute.ipc.IAlphaCloudCallback"
    const val TRANSACTION_CLOUD_REQUEST = IBinder.FIRST_CALL_TRANSACTION + 0
    const val CLOUD_CALLBACK_ON_RESPONSE = IBinder.FIRST_CALL_TRANSACTION + 0
    const val CLOUD_CALLBACK_ON_ERROR = IBinder.FIRST_CALL_TRANSACTION + 1
}

data class CalendarRemoteSnapshot(
    val calendars: List<CalendarAccount> = emptyList(),
    val events: List<CalendarEvent> = emptyList(),
    val agentConnected: Boolean = false,
    val cloudConnected: Boolean = false,
    val cloudAccountEmail: String? = null,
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

    override suspend fun awaitReady(timeoutMs: Long): Boolean {
        if (isConnected) return true
        if (!bound) return false
        return withTimeoutOrNull(timeoutMs) { readySignal.await() } == true && isConnected
    }

    override suspend fun request(frame: CloudRequestFrame, timeoutMs: Long): CloudResponseFrame? {
        if (!isConnected && !awaitReady()) return null
        val binder = remote ?: return null
        if (!binder.isBinderAlive) return null

        val deferred = CompletableDeferred<CloudResponseFrame?>()
        val callback = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                return when (code) {
                    CalendarRemoteRoutes.CLOUD_CALLBACK_ON_RESPONSE -> {
                        data.enforceInterface(CalendarRemoteRoutes.CLOUD_CALLBACK_DESCRIPTOR)
                        val callId = data.readString().orEmpty()
                        val status = data.readInt()
                        data.readString()
                        val inlineBytes = data.createByteArray()
                        val pfd = if (data.readInt() != 0) {
                            ParcelFileDescriptor.CREATOR.createFromParcel(data)
                        } else {
                            null
                        }
                        val bytes = when {
                            pfd != null -> readPfd(pfd)
                            inlineBytes != null -> inlineBytes
                            else -> ByteArray(0)
                        }
                        deferred.complete(
                            CloudResponseFrame(
                                callId = callId,
                                status = status,
                                bodyJson = String(bytes, StandardCharsets.UTF_8),
                            ),
                        )
                        true
                    }
                    CalendarRemoteRoutes.CLOUD_CALLBACK_ON_ERROR -> {
                        data.enforceInterface(CalendarRemoteRoutes.CLOUD_CALLBACK_DESCRIPTOR)
                        val callId = data.readString().orEmpty()
                        val codeStr = data.readString().orEmpty()
                        val msg = data.readString().orEmpty()
                        deferred.complete(
                            CloudResponseFrame(
                                callId = callId,
                                status = 0,
                                bodyJson = "",
                                errorCode = codeStr,
                                errorMessage = msg,
                            ),
                        )
                        true
                    }
                    else -> super.onTransact(code, data, reply, flags)
                }
            }
        }

        val sent = withContext(Dispatchers.IO) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                val payload = frame.bodyJson?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0)
                data.writeInterfaceToken(CalendarRemoteRoutes.PLATFORM_BROKER_DESCRIPTOR)
                data.writeString(frame.callId)
                data.writeString(frame.method)
                data.writeString(frame.path)
                data.writeString(frame.queryJson)
                data.writeString(frame.headersJson)
                data.writeByteArray(if (frame.bodyJson == null) null else payload)
                data.writeInt(0)
                data.writeString(null)
                data.writeString(null)
                data.writeStrongBinder(callback)
                if (remote !== binder || !isCurrent()) return@withContext false
                val ok = binder.transact(CalendarRemoteRoutes.TRANSACTION_CLOUD_REQUEST, data, reply, 0)
                if (ok) reply.readException()
                ok
            } catch (_: RemoteException) {
                false
            } catch (_: SecurityException) {
                false
            } catch (_: RuntimeException) {
                false
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
        if (!sent) return null
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
            ?.takeIf { it.callId == frame.callId && remote === binder && isCurrent() }
    }

    private fun readPfd(pfd: ParcelFileDescriptor): ByteArray {
        return pfd.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8_192)
                var total = 0
                val limit = 2 * 1024 * 1024
                while (total < limit) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    total += read
                }
                out.toByteArray()
            }
        }
    }
}

interface CalendarRemoteSyncClient {
    fun connect()
    fun connect(onRemoteReady: () -> Unit) {
        connect()
    }
    fun disconnect()
    suspend fun fetchRemoteSnapshot(windowStartMs: Long, windowEndMs: Long, zone: ZoneId): CalendarRemoteSnapshot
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
) : CalendarRemoteSyncClient {
    @Volatile
    private var agentLive: Boolean = false

    override fun connect() {
        connect(onRemoteReady = {})
    }

    override fun connect(onRemoteReady: () -> Unit) {
        runCatching {
            agentProbe.tryBind(
                onConnected = {
                    agentLive = true
                    onRemoteReady()
                },
                onDisconnected = { agentLive = false },
            )
        }
        runCatching {
            cloudProbe.connect(
                onConnected = { onRemoteReady() },
                onDisconnected = {},
            )
        }
    }

    override fun disconnect() {
        agentLive = false
        runCatching { agentProbe.unbind() }
        runCatching { cloudProbe.disconnect() }
    }

    override suspend fun fetchRemoteSnapshot(
        windowStartMs: Long,
        windowEndMs: Long,
        zone: ZoneId,
    ): CalendarRemoteSnapshot {
        val timeMin = Instant.ofEpochMilli(windowStartMs).toString()
        val timeMax = Instant.ofEpochMilli(windowEndMs).toString()
        val calendars = mutableListOf<CalendarAccount>()
        val events = mutableListOf<CalendarEvent>()
        var agentConnected = false
        var cloudConnected = false
        var cloudEmail: String? = null

        if (agentLive || agentProbe.isConnected) {
            val encodedMin = urlEncode(timeMin)
            val encodedMax = urlEncode(timeMax)
            val encodedTz = urlEncode(zone.id)
            val feedResp = runCatching {
                agentProbe.request(
                    BrokerRequestFrame(
                        callId = nextCallId("cal-feed"),
                        method = "GET",
                        path = "${CalendarRemoteRoutes.AGENT_CALENDAR_FEED}?timeMin=$encodedMin&timeMax=$encodedMax&timeZone=$encodedTz",
                    ),
                )
            }.getOrNull()
            if (feedResp?.isSuccess == true) {
                val stateField = BinderJsonCodec.extractStringField(feedResp.bodyJson, "state")
                if (stateField != "unavailable") {
                    agentConnected = true
                    events += CalendarSyncJsonParser.parseLifeOpsFeed(feedResp.bodyJson)
                }
            }

            val calResp = runCatching {
                agentProbe.request(
                    BrokerRequestFrame(
                        callId = nextCallId("cal-list"),
                        method = "GET",
                        path = CalendarRemoteRoutes.AGENT_CALENDAR_LIST,
                    ),
                )
            }.getOrNull()
            if (calResp?.isSuccess == true) {
                val parsedCals = CalendarSyncJsonParser.parseLifeOpsCalendars(calResp.bodyJson)
                if (parsedCals.isNotEmpty()) {
                    agentConnected = true
                    calendars += parsedCals
                }
            }
            if (agentConnected && calendars.none { it.source == CalendarSource.AGENT }) {
                calendars += CalendarAccount(
                    id = "agent-primary",
                    displayName = "Alpha Calendar",
                    accountName = "Alpha",
                    source = CalendarSource.AGENT,
                    writable = true,
                    isPrimary = false,
                )
            }
        }

        if (cloudProbe.isConnected || cloudProbe.awaitReady()) {
            val accountsResp = runCatching {
                cloudProbe.request(
                    CloudRequestFrame(
                        callId = nextCallId("gcloud-accts"),
                        method = "GET",
                        path = CalendarRemoteRoutes.CLOUD_GOOGLE_ACCOUNTS,
                    ),
                )
            }.getOrNull()
            var cloudAccounts = if (accountsResp?.isSuccess == true) {
                CalendarSyncJsonParser.parseCloudGoogleAccounts(accountsResp.bodyJson)
            } else {
                emptyList()
            }
            val statusResp = if (accountsResp?.status == 404) {
                runCatching {
                    cloudProbe.request(
                        CloudRequestFrame(
                            callId = nextCallId("gcloud-status"),
                            method = "GET",
                            path = CalendarRemoteRoutes.CLOUD_GOOGLE_STATUS,
                        ),
                    )
                }.getOrNull()
            } else {
                null
            }
            if (cloudAccounts.isEmpty() && statusResp?.isSuccess == true) {
                cloudAccounts = CalendarSyncJsonParser.parseCloudGoogleAccounts(statusResp.bodyJson)
            }

            val queryTargets = cloudAccounts.filter { it.canReadCalendar }.distinctBy { it.grantId }
            cloudEmail = queryTargets.firstNotNullOfOrNull { it.email }
            if (queryTargets.isNotEmpty()) {
                cloudConnected = true
                for (account in queryTargets) {
                    val calAccountId = if (account.grantId.isNotBlank()) "google-${account.grantId}" else "google-primary"
                    if (calendars.none { it.id == calAccountId }) {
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
                    val cloudEventsResp = runCatching {
                        cloudProbe.request(
                            CloudRequestFrame(
                                callId = nextCallId("gcloud-feed"),
                                method = "GET",
                                path = CalendarRemoteRoutes.CLOUD_GOOGLE_CALENDAR_FEED,
                                queryJson = cloudQuery,
                            ),
                        )
                    }.getOrNull()
                    if (cloudEventsResp?.isSuccess == true) {
                        val parsedEvents = CalendarSyncJsonParser.parseGoogleCloudEvents(
                            json = cloudEventsResp.bodyJson,
                            accountEmail = account.email ?: cloudEmail,
                            grantId = account.grantId.takeIf { it.isNotBlank() },
                        )
                        runCatching {
                            Log.d(
                                SYNC_LOG_TAG,
                                "Google calendar feed ok: events=${parsedEvents.size}",
                            )
                        }
                        events += parsedEvents
                    } else {
                        runCatching {
                            Log.w(
                                SYNC_LOG_TAG,
                                "Google calendar feed failed: status=${cloudEventsResp?.status} err=${cloudEventsResp?.errorCode}",
                            )
                        }
                    }
                }
            }
        }

        return CalendarRemoteSnapshot(
            calendars = calendars,
            events = events,
            agentConnected = agentConnected,
            cloudConnected = cloudConnected,
            cloudAccountEmail = cloudEmail,
        )
    }

    override suspend fun createAgentEvent(event: CalendarEvent, zone: ZoneId): CalendarEvent? {
        if (!agentLive && !agentProbe.isConnected) return null
        val body = CalendarSyncJsonParser.buildCreateEventBody(event, zone)
        val response = runCatching {
            agentProbe.request(
                BrokerRequestFrame(
                    callId = nextCallId("cal-create"),
                    method = "POST",
                    path = CalendarRemoteRoutes.AGENT_CALENDAR_EVENTS,
                    bodyJson = body,
                ),
            )
        }.getOrNull() ?: return null
        if (!response.isSuccess) return null
        val parsed = CalendarSyncJsonParser.parseMutationEvent(response.bodyJson)
        val createdId = parsed?.eventId ?: CalendarSyncJsonParser.parseMutationId(response.bodyJson) ?: return null
        return event.copy(
            id = "agent-$createdId",
            eventId = createdId,
            calendarId = parsed?.calendarId ?: event.calendarId,
            source = parsed?.source ?: event.source,
            providerVersion = parsed?.providerVersion ?: event.providerVersion,
            grantId = parsed?.grantId ?: event.grantId,
            cancellationMode = parsed?.cancellationMode ?: event.cancellationMode,
            conferenceUrl = parsed?.conferenceUrl ?: event.conferenceUrl,
            backedByLifeOps = true,
        )
    }

    override suspend fun updateAgentEvent(event: CalendarEvent, zone: ZoneId): CalendarEvent? {
        if (!agentLive && !agentProbe.isConnected) return null
        val expectedVersion = event.providerVersion?.takeIf { it.isNotBlank() }
            ?: resolveProviderVersion(event, zone)
            ?: return null
        val body = CalendarSyncJsonParser.buildUpdateEventBody(
            event = event,
            zone = zone,
            expectedProviderVersion = expectedVersion,
        )
        val encodedId = urlEncode(event.eventId)
        val response = runCatching {
            agentProbe.request(
                BrokerRequestFrame(
                    callId = nextCallId("cal-patch"),
                    method = "PATCH",
                    path = "${CalendarRemoteRoutes.AGENT_CALENDAR_EVENTS}/$encodedId",
                    bodyJson = body,
                ),
            )
        }.getOrNull() ?: return null
        if (!response.isSuccess) return null
        val parsed = CalendarSyncJsonParser.parseMutationEvent(response.bodyJson)
        if (parsed != null && parsed.eventId != event.eventId) return null
        return event.copy(
            providerVersion = parsed?.providerVersion ?: event.providerVersion,
            conferenceUrl = parsed?.conferenceUrl ?: event.conferenceUrl,
            calendarId = parsed?.calendarId ?: event.calendarId,
            grantId = parsed?.grantId ?: event.grantId,
            backedByLifeOps = true,
        )
    }

    override suspend fun deleteAgentEvent(eventId: String): Boolean {
        return deleteAgentEvent(
            CalendarEvent(
                id = "agent-$eventId",
                eventId = eventId,
                calendarId = "agent-primary",
                calendarName = "Alpha Agent",
                source = CalendarSource.AGENT,
                title = "",
                startEpochMs = System.currentTimeMillis(),
                endEpochMs = System.currentTimeMillis() + 3_600_000L,
                backedByLifeOps = true,
            ),
        )
    }

    override suspend fun deleteAgentEvent(event: CalendarEvent): Boolean {
        if (!agentLive && !agentProbe.isConnected) return false
        val expectedVersion = event.providerVersion?.takeIf { it.isNotBlank() }
            ?: resolveProviderVersion(event, ZoneId.systemDefault())
            ?: return false
        val encodedId = urlEncode(event.eventId)
        val query = CalendarSyncJsonParser.buildDeleteEventQuery(
            event = event,
            expectedProviderVersion = expectedVersion,
        )
        val response = runCatching {
            agentProbe.request(
                BrokerRequestFrame(
                    callId = nextCallId("cal-del"),
                    method = "DELETE",
                    path = "${CalendarRemoteRoutes.AGENT_CALENDAR_EVENTS}/$encodedId?$query",
                ),
            )
        }.getOrNull() ?: return false
        return response.isSuccess
    }

    private suspend fun resolveProviderVersion(event: CalendarEvent, zone: ZoneId): String? {
        val windowStart = (event.startEpochMs - 86_400_000L).coerceAtLeast(0L)
        val windowEnd = maxOf(event.endEpochMs, event.startEpochMs) + 86_400_000L
        val timeMin = urlEncode(Instant.ofEpochMilli(windowStart).toString())
        val timeMax = urlEncode(Instant.ofEpochMilli(windowEnd).toString())
        val tz = urlEncode(zone.id)
        val feedResp = runCatching {
            agentProbe.request(
                BrokerRequestFrame(
                    callId = nextCallId("cal-ver"),
                    method = "GET",
                    path = "${CalendarRemoteRoutes.AGENT_CALENDAR_FEED}?timeMin=$timeMin&timeMax=$timeMax&timeZone=$tz",
                ),
            )
        }.getOrNull() ?: return null
        if (!feedResp.isSuccess) return null
        return CalendarSyncJsonParser.parseLifeOpsFeed(feedResp.bodyJson)
            .firstOrNull { it.eventId == event.eventId }
            ?.providerVersion
            ?.takeIf { it.isNotBlank() }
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
        idempotencyKey: String = "native-cal-${UUID.randomUUID().toString().take(12)}",
    ): String {
        val startIso = Instant.ofEpochMilli(event.startEpochMs).toString()
        val endIso = Instant.ofEpochMilli(event.endEpochMs).toString()
        val tz = if (event.isAllDay) "UTC" else zone.id
        val explicitCalendarId = normalizeLifeOpsCalendarId(event.calendarId)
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
        idempotencyKey: String = "native-cal-upd-${UUID.randomUUID().toString().take(12)}",
    ): String {
        val startIso = Instant.ofEpochMilli(event.startEpochMs).toString()
        val endIso = Instant.ofEpochMilli(event.endEpochMs).toString()
        val tz = if (event.isAllDay) "UTC" else zone.id
        val explicitCalendarId = normalizeLifeOpsCalendarId(event.calendarId)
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
        idempotencyKey: String = "native-cal-del-${UUID.randomUUID().toString().take(12)}",
    ): String {
        val mode = event.cancellationMode.takeIf { it in VALID_CANCELLATION_MODES }
            ?: CalendarEvent.DEFAULT_CANCELLATION_MODE
        val params = mutableListOf(
            "expectedProviderVersion" to expectedProviderVersion,
            "idempotencyKey" to idempotencyKey,
            "cancellationMode" to mode,
            "notifyAttendees" to "false",
        )
        normalizeLifeOpsCalendarId(event.calendarId)?.let { params += "calendarId" to it }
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

    private fun JSONObject.writable(): Boolean =
        (!has("readOnly") || opt("readOnly") == false) && (!has("writable") || opt("writable") == true)

    fun parseMutationEvent(json: String?): CalendarEvent? =
        parseObject(json)?.optJSONObject("event")?.let(::parseLifeOpsEventObject)

    fun parseMutationId(json: String?): String? {
        val root = parseObject(json) ?: return null
        return if (root.has("event")) root.optJSONObject("event")?.string("id") else root.string("id")
    }

    fun parseLifeOpsCalendars(json: String?): List<CalendarAccount> {
        if (json.isNullOrBlank()) return emptyList()
        return parseObject(json)?.optJSONArray("calendars").objects().mapNotNull { obj ->
            val id = obj.string("id", "calendarId") ?: return@mapNotNull null
            val summary = obj.string("summary", "title", "name") ?: "Alpha Calendar"
            val account = obj.string("accountEmail", "provider") ?: "Alpha Agent"
            val provider = obj.string("provider")
            val grantId = obj.string("grantId")
            val writable = obj.writable()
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
                grantId = grantId,
            )
        }
    }

    fun parseLifeOpsFeed(json: String?): List<CalendarEvent> {
        if (json.isNullOrBlank()) return emptyList()
        return parseObject(json)?.optJSONArray("events").objects().mapNotNull(::parseLifeOpsEventObject)
    }

    private fun parseLifeOpsEventObject(obj: JSONObject): CalendarEvent? {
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
        val editable = obj.writable()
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
            grantId = grantId,
            cancellationMode = cancellationMode,
            backedByLifeOps = true,
            conferenceUrl = extractConferenceUrl(obj),
        )
    }

    private fun extractConferenceUrl(obj: JSONObject): String? {
        for (key in listOf("hangoutLink", "conferenceUrl", "conferenceUri", "meetingUrl", "videoLink")) {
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

    private fun resolveCancellationMode(obj: JSONObject, provider: String?): String {
        obj.string("cancellationMode")?.takeIf { it in VALID_CANCELLATION_MODES }?.let { return it }
        if (provider.equals("google", ignoreCase = true)) {
            val organizerIsSelf = obj.optJSONObject("organizer")?.opt("self")
            val ownAttendee = obj.optJSONArray("attendees").objects().firstOrNull { it.opt("self") == true }
            if (organizerIsSelf == false ||
                (organizerIsSelf != true && ownAttendee != null && ownAttendee.opt("organizer") != true)
            ) return CalendarEvent.DECLINE_CANCELLATION_MODE
        }
        return CalendarEvent.DEFAULT_CANCELLATION_MODE
    }

    private fun normalizeLifeOpsCalendarId(calendarId: String?): String? {
        val clean = calendarId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (clean == "agent-primary" || clean == "local-primary" || clean == "google-primary") null else clean
    }

    private fun encodeQueryParam(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name()).replace("+", "%20")

    fun parseCloudGoogleAccounts(json: String?): List<CloudGoogleAccountSummary> {
        if (json.isNullOrBlank()) return emptyList()
        val trimmed = json.trim()
        val rawObjects = if (trimmed.startsWith("[")) {
            try {
                JSONArray(trimmed).objects()
            } catch (_: JSONException) {
                return emptyList()
            }
        } else {
            val root = parseObject(trimmed) ?: return emptyList()
            when {
                root.has("accounts") -> root.optJSONArray("accounts").objects()
                root.has("data") -> root.optJSONArray("data").objects()
                else -> listOf(root)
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
        val calName = accountEmail?.takeIf { it.isNotBlank() } ?: "Google Calendar"
        return (root.optJSONArray("events") ?: root.optJSONArray("items")).objects().mapNotNull { obj ->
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

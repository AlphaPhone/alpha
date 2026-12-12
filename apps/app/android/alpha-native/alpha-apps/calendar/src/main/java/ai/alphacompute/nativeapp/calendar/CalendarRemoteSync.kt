package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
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

class AndroidCloudBrokerProbe(context: Context) : CloudBrokerProbe {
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
        get() = bound && remote?.isBinderAlive == true

    override fun connect() {
        connect(onConnected = {}, onDisconnected = {})
    }

    override fun connect(onConnected: () -> Unit, onDisconnected: () -> Unit) {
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
                remote = service
                readySignal.complete(service != null)
                if (service != null) {
                    connectedListener?.invoke()
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                remote = null
                bound = false
                readySignal.complete(false)
                disconnectedListener?.invoke()
            }

            override fun onBindingDied(name: ComponentName?) {
                remote = null
                bound = false
                readySignal.complete(false)
                disconnectedListener?.invoke()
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
        val conn = connection ?: return
        if (bound) {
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
    suspend fun awaitConnected(timeoutMs: Long = 2_500L): Boolean = true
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
            val statusResp = if (cloudAccounts.isEmpty()) {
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

            cloudEmail = cloudAccounts.firstOrNull { !it.email.isNullOrBlank() }?.email
                ?: BinderJsonCodec.extractStringField(accountsResp?.bodyJson, "email", "accountEmail")
                ?: BinderJsonCodec.extractStringField(statusResp?.bodyJson, "email", "accountEmail")
            val statusOk = cloudAccounts.isNotEmpty() ||
                (statusResp?.isSuccess == true &&
                    (statusResp.bodyJson.contains("\"connected\":true") || !cloudEmail.isNullOrBlank()))

            if (statusOk) {
                cloudConnected = true
                val readableAccounts = cloudAccounts.filter { it.canReadCalendar }
                val queryTargets = if (readableAccounts.isNotEmpty()) {
                    readableAccounts
                } else {
                    listOf(
                        CloudGoogleAccountSummary(
                            grantId = "",
                            email = cloudEmail,
                            canReadCalendar = true,
                            canWriteCalendar = false,
                        ),
                    )
                }
                for (account in queryTargets) {
                    val calAccountId = if (account.grantId.isNotBlank()) "google-${account.grantId}" else "google-primary"
                    val alreadyRepresented = calendars.any { existing ->
                        existing.id == calAccountId ||
                            (existing.source == CalendarSource.GOOGLE_CLOUD &&
                                account.grantId.isNotBlank() &&
                                existing.grantId == account.grantId)
                    }
                    if (!alreadyRepresented) {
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
                                "Google calendar feed ok: events=${parsedEvents.size} email=${account.email ?: cloudEmail}",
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
        val createdId = parsed?.eventId ?: BinderJsonCodec.extractStringField(response.bodyJson, "id") ?: event.eventId
        return event.copy(
            id = "agent-$createdId",
            eventId = createdId,
            calendarId = parsed?.calendarId ?: event.calendarId,
            source = parsed?.source ?: event.source,
            providerVersion = parsed?.providerVersion ?: event.providerVersion,
            grantId = parsed?.grantId ?: event.grantId,
            cancellationMode = parsed?.cancellationMode ?: event.cancellationMode,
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
        return event.copy(
            providerVersion = parsed?.providerVersion ?: event.providerVersion,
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
        val feedEvents = CalendarSyncJsonParser.parseLifeOpsFeed(feedResp.bodyJson)
        val matched = feedEvents.singleOrNull {
            it.eventId == event.eventId && it.source == event.source &&
                it.grantId == event.grantId && it.calendarId == event.calendarId
        }
        return matched?.providerVersion?.takeIf { it.isNotBlank() }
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

    fun parseMutationEvent(json: String?): CalendarEvent? {
        if (json.isNullOrBlank()) return null
        val eventSlice = extractObjectSlice(json, "event") ?: return null
        return parseLifeOpsEventObject(eventSlice)
    }

    private val deniedWrite = Regex(""""readOnly"\s*:\s*true|"writable"\s*:\s*false""")
    private val hasRole = Regex(""""accessRole"\s*:""")

    private fun mayWrite(obj: String): Boolean {
        if (deniedWrite.containsMatchIn(obj)) return false
        if (!hasRole.containsMatchIn(obj)) return true
        return when (BinderJsonCodec.extractStringField(obj, "accessRole")?.lowercase()) {
            "owner", "writer" -> true
            else -> false
        }
    }

    fun parseLifeOpsCalendars(json: String?): List<CalendarAccount> {
        if (json.isNullOrBlank()) return emptyList()
        val arraySlice = extractArraySlice(json, "calendars") ?: return emptyList()
        return splitTopLevelObjects(arraySlice).mapNotNull { obj ->
            val id = BinderJsonCodec.extractStringField(obj, "id", "calendarId") ?: return@mapNotNull null
            val summary = BinderJsonCodec.extractStringField(obj, "summary", "title", "name") ?: "Alpha Calendar"
            val account = BinderJsonCodec.extractStringField(obj, "accountEmail", "email", "account", "provider") ?: "Alpha Agent"
            val provider = BinderJsonCodec.extractStringField(obj, "provider")
            val grantId = BinderJsonCodec.extractStringField(obj, "grantId", "connectionId")?.takeIf { it.isNotBlank() }
            val writable = mayWrite(obj)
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
                isPrimary = obj.contains("\"primary\":true"),
                grantId = grantId,
            )
        }
    }

    fun parseLifeOpsFeed(json: String?): List<CalendarEvent> {
        if (json.isNullOrBlank()) return emptyList()
        val arraySlice = extractArraySlice(json, "events") ?: return emptyList()
        return splitTopLevelObjects(arraySlice).mapNotNull(::parseLifeOpsEventObject)
    }

    private fun parseLifeOpsEventObject(obj: String): CalendarEvent? {
        val id = BinderJsonCodec.extractStringField(obj, "id") ?: return null
        val title = BinderJsonCodec.extractStringField(obj, "title", "summary") ?: "Untitled event"
        val startRaw = BinderJsonCodec.extractStringField(obj, "startAt") ?: return null
        val endRaw = BinderJsonCodec.extractStringField(obj, "endAt") ?: startRaw
        val isAllDay = obj.contains("\"isAllDay\":true") || (startRaw.length == 10 && !startRaw.contains('T'))
        val startMs = parseIsoEpochMs(startRaw, isAllDay) ?: return null
        val endMs = parseIsoEpochMs(endRaw, isAllDay)?.takeIf { it > startMs }
            ?: if (isAllDay) startMs + 86_400_000L else startMs + 3_600_000L
        val calId = BinderJsonCodec.extractStringField(obj, "calendarId") ?: "agent-primary"
        val calSummary = BinderJsonCodec.extractStringField(obj, "calendarSummary") ?: "Alpha Agent"
        val provider = BinderJsonCodec.extractStringField(obj, "provider")
        val grantId = BinderJsonCodec.extractStringField(obj, "grantId", "connectionId")?.takeIf { it.isNotBlank() }
        val source = if (provider.equals("google", ignoreCase = true)) {
            CalendarSource.GOOGLE_CLOUD
        } else {
            CalendarSource.AGENT
        }
        val providerVersion = extractProviderVersion(obj)
        val cancellationMode = resolveCancellationMode(obj, provider)
        val editable = mayWrite(obj)
        return CalendarEvent(
            id = "agent-$id",
            eventId = id,
            calendarId = calId,
            calendarName = calSummary,
            source = source,
            title = title,
            description = BinderJsonCodec.extractStringField(obj, "description").orEmpty(),
            location = BinderJsonCodec.extractStringField(obj, "location").orEmpty(),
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

    private fun extractConferenceUrl(obj: String): String? {
        val direct = BinderJsonCodec.extractStringField(
            obj,
            "hangoutLink",
            "conferenceUrl",
            "conferenceUri",
            "meetingUrl",
            "videoLink",
        )
        CalendarMeetingLinkExtractor.sanitizeMeetingUrl(direct)?.let { return it }
        val confSlice = extractObjectSlice(obj, "conferenceData") ?: return null
        val entryPoints = extractArraySlice(confSlice, "entryPoints") ?: return null
        for (entry in splitTopLevelObjects(entryPoints)) {
            val entryType = BinderJsonCodec.extractStringField(entry, "entryPointType")
            if (entryType == null || entryType.equals("video", ignoreCase = true)) {
                val uri = BinderJsonCodec.extractStringField(entry, "uri")
                CalendarMeetingLinkExtractor.sanitizeMeetingUrl(uri)?.let { return it }
            }
        }
        return null
    }

    private fun extractProviderVersion(obj: String): String? {
        val metadataSlice = extractObjectSlice(obj, "metadata")
        val metadataEtag = metadataSlice?.let { BinderJsonCodec.extractStringField(it, "etag") }?.takeIf { it.isNotBlank() }
        if (metadataEtag != null) return metadataEtag
        val directVersion = BinderJsonCodec.extractStringField(obj, "providerVersion", "etag")?.takeIf { it.isNotBlank() }
        if (directVersion != null) return directVersion
        return BinderJsonCodec.extractStringField(obj, "updatedAt")?.takeIf { it.isNotBlank() }
    }

    private fun resolveCancellationMode(obj: String, provider: String?): String {
        val explicit = BinderJsonCodec.extractStringField(obj, "cancellationMode")?.takeIf { it in VALID_CANCELLATION_MODES }
        if (explicit != null) return explicit
        if (provider.equals("google", ignoreCase = true)) {
            val organizerSlice = extractObjectSlice(obj, "organizer")
            if (organizerSlice != null && organizerSlice.contains("\"self\":false")) {
                return CalendarEvent.DECLINE_CANCELLATION_MODE
            }
            val attendeesSlice = extractArraySlice(obj, "attendees")
            if (attendeesSlice != null) {
                val ownAttendee = splitTopLevelObjects(attendeesSlice).firstOrNull { it.contains("\"self\":true") }
                if (ownAttendee != null && !ownAttendee.contains("\"organizer\":true") &&
                    (organizerSlice == null || !organizerSlice.contains("\"self\":true"))
                ) {
                    return CalendarEvent.DECLINE_CANCELLATION_MODE
                }
            }
        }
        return CalendarEvent.DEFAULT_CANCELLATION_MODE
    }

    internal fun normalizeLifeOpsCalendarId(calendarId: String?): String? {
        val clean = calendarId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (clean == "agent-primary" || clean == "local-primary" || clean == "google-primary") null else clean
    }

    private fun encodeQueryParam(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name()).replace("+", "%20")

    fun parseCloudGoogleAccounts(json: String?): List<CloudGoogleAccountSummary> {
        if (json.isNullOrBlank()) return emptyList()
        val trimmed = json.trim()
        val rawObjects: List<String> = when {
            trimmed.startsWith("[") -> splitTopLevelObjects(trimmed)
            trimmed.startsWith("{") -> {
                val arr = extractArraySlice(trimmed, "accounts")
                    ?: extractArraySlice(trimmed, "data")
                if (arr != null) {
                    splitTopLevelObjects(arr)
                } else {
                    listOf(trimmed)
                }
            }
            else -> emptyList()
        }
        return rawObjects.mapNotNull { obj ->
            if (Regex(""""connected"\s*:\s*false""").containsMatchIn(obj)) return@mapNotNull null
            val identitySlice = extractObjectSlice(obj, "identity")
            val email = BinderJsonCodec.extractStringField(identitySlice, "email", "accountEmail")
                ?: BinderJsonCodec.extractStringField(obj, "email", "accountEmail")
            val grantId = BinderJsonCodec.extractStringField(obj, "connectionId", "grantId", "id").orEmpty()
            val explicitConnected = Regex(""""connected"\s*:\s*true""").containsMatchIn(obj)
            if (!explicitConnected && email.isNullOrBlank() && grantId.isBlank()) {
                return@mapNotNull null
            }
            val capsSlice = extractArraySlice(obj, "grantedCapabilities")
            val canRead = if (capsSlice != null) {
                capsSlice.contains("\"google.calendar.read\"")
            } else {
                true
            }
            val canWrite = if (capsSlice != null) {
                capsSlice.contains("\"google.calendar.write\"")
            } else {
                false
            }
            CloudGoogleAccountSummary(
                grantId = grantId,
                email = email?.takeIf { it.isNotBlank() },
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
        val arraySlice = extractArraySlice(json, "events")
            ?: extractArraySlice(json, "items")
            ?: return emptyList()
        val calName = accountEmail?.takeIf { it.isNotBlank() } ?: "Google Calendar"
        return splitTopLevelObjects(arraySlice).mapNotNull { obj ->
            val id = BinderJsonCodec.extractStringField(obj, "id", "externalId") ?: return@mapNotNull null
            val title = BinderJsonCodec.extractStringField(obj, "summary", "title")?.takeIf { it.isNotBlank() }
                ?: "Untitled event"
            val startObj = extractObjectSlice(obj, "start")
            val endObj = extractObjectSlice(obj, "end")
            val startRaw = BinderJsonCodec.extractStringField(obj, "startAt")
                ?: BinderJsonCodec.extractStringField(startObj, "dateTime", "date")
                ?: return@mapNotNull null
            val endRaw = BinderJsonCodec.extractStringField(obj, "endAt")
                ?: BinderJsonCodec.extractStringField(endObj, "dateTime", "date")
                ?: startRaw
            val isAllDay = obj.contains("\"isAllDay\":true") || (startRaw.length == 10 && !startRaw.contains('T'))
            val startMs = parseIsoEpochMs(startRaw, isAllDay) ?: return@mapNotNull null
            val endMs = parseIsoEpochMs(endRaw, isAllDay)?.takeIf { it > startMs }
                ?: if (isAllDay) startMs + 86_400_000L else startMs + 3_600_000L
            CalendarEvent(
                id = "cloud-$id",
                eventId = id,
                calendarId = BinderJsonCodec.extractStringField(obj, "calendarId") ?: "google-primary",
                calendarName = calName,
                source = CalendarSource.GOOGLE_CLOUD,
                title = title,
                description = BinderJsonCodec.extractStringField(obj, "description").orEmpty(),
                location = BinderJsonCodec.extractStringField(obj, "location").orEmpty(),
                startEpochMs = startMs,
                endEpochMs = endMs,
                isAllDay = isAllDay,
                editable = false,
                providerVersion = BinderJsonCodec.extractStringField(obj, "etag", "providerVersion"),
                grantId = grantId ?: BinderJsonCodec.extractStringField(obj, "grantId"),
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

    private fun extractArraySlice(json: String, key: String): String? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*\[""")
        val match = pattern.find(json) ?: return null
        val start = match.range.last
        var inString = false
        var escaped = false
        var depth = 0
        for (i in start until json.length) {
            val ch = json[i]
            if (inString) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') inString = false
                continue
            }
            when (ch) {
                '"' -> inString = true
                '[' -> depth += 1
                ']' -> {
                    depth -= 1
                    if (depth == 0) return json.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private fun extractObjectSlice(json: String, key: String): String? {
        val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*\{""")
        val match = pattern.find(json) ?: return null
        val start = match.range.last
        var inString = false
        var escaped = false
        var depth = 0
        for (i in start until json.length) {
            val ch = json[i]
            if (inString) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') inString = false
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> depth += 1
                '}' -> {
                    depth -= 1
                    if (depth == 0) return json.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private fun splitTopLevelObjects(arrayJson: String): List<String> {
        val objects = mutableListOf<String>()
        var inString = false
        var escaped = false
        var depth = 0
        var start = -1
        for (i in arrayJson.indices) {
            val ch = arrayJson[i]
            if (inString) {
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') inString = false
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) start = i
                    depth += 1
                }
                '}' -> {
                    if (depth > 0) {
                        depth -= 1
                        if (depth == 0 && start >= 0) {
                            objects += arrayJson.substring(start, i + 1)
                            start = -1
                        }
                    }
                }
            }
        }
        return objects
    }
}

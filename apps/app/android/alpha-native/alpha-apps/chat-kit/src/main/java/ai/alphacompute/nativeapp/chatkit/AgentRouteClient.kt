package ai.alphacompute.nativeapp.chatkit

import ai.alphacompute.nativeapp.common.ipc.AgentConnectionState
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.ResidentConnection
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import ai.alphacompute.nativeapp.common.ipc.forSession
import android.content.Context
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface AgentHttpResult {
    data class Success(
        val status: Int,
        val bodyJson: String,
        val json: JsonObject?,
    ) : AgentHttpResult

    data class HttpError(
        val status: Int,
        val code: String,
        val message: String,
    ) : AgentHttpResult

    data class Unreachable(
        val reason: String,
    ) : AgentHttpResult
}

sealed interface AgentBinaryResult {
    data class Success(
        val status: Int,
        val bytes: ByteArray,
    ) : AgentBinaryResult {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Success) return false
            return status == other.status && bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int = 31 * status + bytes.contentHashCode()
    }

    data class HttpError(
        val status: Int,
        val code: String,
        val message: String,
    ) : AgentBinaryResult

    data class Unreachable(
        val reason: String,
    ) : AgentBinaryResult
}

data class ReplyDraftTurn(
    val direction: String,
    val dateEpochMs: Long,
    val body: String,
)

sealed interface ReplyDraftResult {
    data class Drafted(val draft: String) : ReplyDraftResult
    data object Empty : ReplyDraftResult
    data class Failed(val reason: String) : ReplyDraftResult
}

object UrlQueryCodec {
    fun encodeComponent(raw: String): String {
        val bytes = raw.toByteArray(StandardCharsets.UTF_8)
        val out = StringBuilder(bytes.size + 8)
        for (byte in bytes) {
            val code = byte.toInt() and 0xFF
            val isUnreserved = (code in 'A'.code..'Z'.code) ||
                (code in 'a'.code..'z'.code) ||
                (code in '0'.code..'9'.code) ||
                code == '-'.code || code == '_'.code || code == '.'.code || code == '~'.code
            if (isUnreserved) {
                out.append(code.toChar())
            } else {
                out.append('%')
                out.append(code.toString(16).uppercase(Locale.ROOT).padStart(2, '0'))
            }
        }
        return out.toString()
    }

    fun decodeComponent(raw: String, plusAsSpace: Boolean = true): String {
        val normalized = if (plusAsSpace) raw.replace('+', ' ') else raw
        if (!normalized.contains('%')) return normalized
        val out = ByteArrayOutputStream(normalized.length)
        var i = 0
        while (i < normalized.length) {
            val ch = normalized[i]
            if (ch == '%' && i + 2 < normalized.length) {
                val hi = normalized[i + 1].digitToIntOrNull(16)
                val lo = normalized[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val next = normalized.offsetByCodePoints(i, 1)
            out.write(normalized.substring(i, next).toByteArray(StandardCharsets.UTF_8))
            i = next
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    fun buildPathWithQuery(basePath: String, params: List<Pair<String, String?>>): String {
        val nonNull = params.filter { !it.second.isNullOrEmpty() }
        if (nonNull.isEmpty()) return basePath
        val query = nonNull.joinToString("&") { (k, v) ->
            "${encodeComponent(k)}=${encodeComponent(v!!)}"
        }
        return "$basePath?$query"
    }

    fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val key = decodeComponent(if (eq >= 0) pair.substring(0, eq) else pair).trim()
            if (key.isEmpty()) continue
            val value = if (eq >= 0) decodeComponent(pair.substring(eq + 1)) else ""
            result[key] = value
        }
        return result
    }
}

interface ResidentAgentClient : ResidentConnection {
    suspend fun get(
        path: String,
        timeoutMs: Long = AlphaBinderContract.DEFAULT_REQUEST_TIMEOUT_MS,
    ): AgentHttpResult

    suspend fun getBytes(
        path: String,
        timeoutMs: Long = AlphaBinderContract.DEFAULT_REQUEST_TIMEOUT_MS,
    ): AgentBinaryResult

    suspend fun post(
        path: String,
        bodyJson: String? = "{}",
        timeoutMs: Long = AlphaBinderContract.DEFAULT_REQUEST_TIMEOUT_MS,
    ): AgentHttpResult

    suspend fun patch(
        path: String,
        bodyJson: String? = "{}",
        timeoutMs: Long = AlphaBinderContract.DEFAULT_REQUEST_TIMEOUT_MS,
    ): AgentHttpResult = AgentHttpResult.Unreachable("PATCH is not supported by this client.")

    suspend fun delete(
        path: String,
        timeoutMs: Long = AlphaBinderContract.DEFAULT_REQUEST_TIMEOUT_MS,
    ): AgentHttpResult = AgentHttpResult.Unreachable("DELETE is not supported by this client.")

    suspend fun requestReplyDraft(
        participant: String?,
        messages: List<ReplyDraftTurn>,
        truncated: Boolean = false,
    ): ReplyDraftResult
}

class BinderResidentAgentClient(
    private val probe: BinderBrokerProbe,
    private val clientTag: String,
) : ResidentAgentClient {
    private val _connectionState = MutableStateFlow(
        AgentConnectionState(
            mode = TransportMode.LOCAL_FALLBACK,
            modelLabel = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
            detail = "Waiting for Alpha Core",
        ),
    )
    override val signInRequired get() = probe.signInRequired
    override val ownerSession = probe.ownerSession
    override val connectionState: StateFlow<AgentConnectionState> = _connectionState.asStateFlow()

    override fun connect() {
        val bound = runCatching {
            probe.tryBind(
                onConnected = { statusJson ->
                    val parsedModel = BinderJsonCodec.extractStringField(statusJson, "model", "localModel")
                        ?: AlphaBinderContract.DEFAULT_LOCAL_MODEL
                    _connectionState.value = AgentConnectionState(
                        mode = TransportMode.BINDER_LIVE,
                        modelLabel = parsedModel,
                        detail = "Binder IPC (${AlphaBinderContract.CORE_PACKAGE})",
                    )
                },
                onDisconnected = {
                    _connectionState.value = AgentConnectionState(
                        mode = TransportMode.LOCAL_FALLBACK,
                        modelLabel = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
                        detail = "Alpha Core disconnected",
                    )
                },
            )
        }.getOrDefault(false)
        if (!bound && !probe.isConnected) {
            _connectionState.value = AgentConnectionState(
                mode = TransportMode.LOCAL_FALLBACK,
                modelLabel = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
                detail = "Alpha Core unavailable",
            )
        }
    }

    override fun disconnect() {
        runCatching { probe.unbind() }
        _connectionState.value = AgentConnectionState(
            mode = TransportMode.LOCAL_FALLBACK,
            modelLabel = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
            detail = "Alpha Core disconnected",
        )
    }

    override suspend fun get(path: String, timeoutMs: Long): AgentHttpResult =
        execute(method = "GET", path = path, bodyJson = null, timeoutMs = timeoutMs)

    override suspend fun getBytes(path: String, timeoutMs: Long): AgentBinaryResult {
        if (!probe.isConnected && _connectionState.value.mode != TransportMode.BINDER_LIVE) {
            return AgentBinaryResult.Unreachable("Alpha service is not connected.")
        }
        val session = ownerSession.value
            ?: return AgentBinaryResult.Unreachable("Alpha is still connecting to your account.")
        val frame = BrokerRequestFrame(
            callId = "$clientTag-${UUID.randomUUID().toString().take(8)}",
            method = "GET",
            path = path,
            bodyJson = null,
            expectsBinary = true,
        )
        val response = try {
            probe.forSession(session).request(frame, timeoutMs)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return AgentBinaryResult.Unreachable("Alpha service did not respond in time.")
        if (response.errorCode != null) {
            val detail = humanizeTransportError(response.errorCode, response.errorMessage)
            return AgentBinaryResult.Unreachable(detail)
        }
        if (response.status !in 200..299) {
            val parsed = JsonParser.parseObjectOrNull(response.bodyJson)
            val nestedError = parsed?.objectOrNull("error")
            val code = nestedError?.nonBlankStringOrNull("code")
                ?: parsed?.nonBlankStringOrNull("code")
                ?: "HTTP_${response.status}"
            val rawMessage = nestedError?.nonBlankStringOrNull("message")
                ?: parsed?.nonBlankStringOrNull("message")
                ?: parsed?.nonBlankStringOrNull("error")
                ?: "Request failed (${response.status})."
            val message = humanizeTransportError(code, rawMessage)
            return AgentBinaryResult.HttpError(response.status, code, message)
        }
        return AgentBinaryResult.Success(
            status = response.status,
            bytes = response.rawBodyBytes(),
        )
    }

    override suspend fun post(path: String, bodyJson: String?, timeoutMs: Long): AgentHttpResult =
        execute(method = "POST", path = path, bodyJson = bodyJson, timeoutMs = timeoutMs)

    override suspend fun patch(path: String, bodyJson: String?, timeoutMs: Long): AgentHttpResult =
        execute(method = "PATCH", path = path, bodyJson = bodyJson, timeoutMs = timeoutMs)

    override suspend fun delete(path: String, timeoutMs: Long): AgentHttpResult =
        execute(method = "DELETE", path = path, bodyJson = null, timeoutMs = timeoutMs)

    override suspend fun requestReplyDraft(
        participant: String?,
        messages: List<ReplyDraftTurn>,
        truncated: Boolean,
    ): ReplyDraftResult {
        val session = ownerSession.value
        val tail = messages
            .filter { it.body.isNotBlank() }
            .sortedBy { it.dateEpochMs }
            .takeLast(MAX_DRAFT_TAIL)
        if (tail.isEmpty()) return ReplyDraftResult.Empty
        if (OtpRedactionGuard.containsCredential(participant) || tail.any { OtpRedactionGuard.containsCredential(it.body) }) {
            return ReplyDraftResult.Failed("Unavailable for private alerts or account setup.")
        }
        val body = JsonWriter.obj {
            put("participant", participant?.trim()?.takeIf { it.isNotEmpty() })
            putArray("messages") {
                for (turn in tail) {
                    addObject {
                        put("direction", if (turn.direction == "out") "out" else "in")
                        put("date", turn.dateEpochMs)
                        put("body", turn.body)
                    }
                }
            }
            put("truncated", truncated || messages.size > tail.size)
        }
        return when (val response = execute(
            "POST", PATH_REPLY_DRAFT, body, AlphaBinderContract.CHAT_REQUEST_TIMEOUT_MS, session,
        )) {
            is AgentHttpResult.Success -> {
                val draft = response.json?.nonBlankStringOrNull("draft")
                if (draft != null) ReplyDraftResult.Drafted(draft) else ReplyDraftResult.Empty
            }
            is AgentHttpResult.HttpError -> ReplyDraftResult.Failed(response.message)
            is AgentHttpResult.Unreachable -> ReplyDraftResult.Failed(response.reason)
        }
    }

    private suspend fun execute(
        method: String,
        path: String,
        bodyJson: String?,
        timeoutMs: Long,
        session: ResidentSession? = ownerSession.value,
    ): AgentHttpResult {
        if (!probe.isConnected && _connectionState.value.mode != TransportMode.BINDER_LIVE) {
            return AgentHttpResult.Unreachable("Alpha service is not connected.")
        }
        val frame = BrokerRequestFrame(
            callId = "$clientTag-${UUID.randomUUID().toString().take(8)}",
            method = method,
            path = path,
            bodyJson = bodyJson,
        )
        if (session == null) return AgentHttpResult.Unreachable("Alpha is still connecting to your account.")
        val response = try {
            probe.forSession(session).request(frame, timeoutMs)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return AgentHttpResult.Unreachable("Alpha could not confirm the result. Check before retrying.")
        if (response.errorCode != null) {
            val detail = humanizeTransportError(response.errorCode, response.errorMessage)
            return AgentHttpResult.Unreachable(detail)
        }
        val parsed = JsonParser.parseObjectOrNull(response.bodyJson)
        if (response.status !in 200..299) {
            val nestedError = parsed?.objectOrNull("error")
            val code = nestedError?.nonBlankStringOrNull("code")
                ?: parsed?.nonBlankStringOrNull("code")
                ?: "HTTP_${response.status}"
            val rawMessage = nestedError?.nonBlankStringOrNull("message")
                ?: parsed?.nonBlankStringOrNull("message")
                ?: parsed?.nonBlankStringOrNull("error")
                ?: "Request failed (${response.status})."
            val message = humanizeTransportError(code, rawMessage)
            return AgentHttpResult.HttpError(response.status, code, message)
        }
        return AgentHttpResult.Success(
            status = response.status,
            bodyJson = response.bodyJson,
            json = parsed,
        )
    }

    companion object {
        const val PATH_REPLY_DRAFT = "/api/messages/reply-draft"
        private const val MAX_DRAFT_TAIL = 20
        private val RAW_CODE_REGEX = Regex("^[A-Z0-9_:-]+$")

        internal fun humanizeTransportError(code: String?, rawMessage: String?): String {
            val trimmed = rawMessage?.trim().orEmpty()
            val normalizedCode = (code ?: trimmed).trim().uppercase()
            val isRawMachineCode = trimmed.isEmpty() || RAW_CODE_REGEX.matches(trimmed)
            return when {
                normalizedCode == "NOT_READY" || trimmed.equals("NOT_READY", ignoreCase = true) ->
                    "Alpha service is still starting up. Try again in a moment."
                normalizedCode in setOf("UNAVAILABLE", "DISCONNECTED", "SERVICE_UNAVAILABLE") && isRawMachineCode ->
                    "Alpha service is not connected yet."
                normalizedCode == "TIMEOUT" && isRawMachineCode ->
                    "Alpha service did not respond in time."
                isRawMachineCode ->
                    "Could not reach Alpha right now. Try again in a moment."
                else -> trimmed
            }
        }

        fun create(context: Context, clientTag: String): ResidentAgentClient =
            BinderResidentAgentClient(
                probe = AndroidBinderBrokerProbe(context.applicationContext),
                clientTag = clientTag,
            )
    }
}

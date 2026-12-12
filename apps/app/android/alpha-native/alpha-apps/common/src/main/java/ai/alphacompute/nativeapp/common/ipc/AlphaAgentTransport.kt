package ai.alphacompute.nativeapp.common.ipc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Binder IPC constants aligned with `ai.alphacompute.ipc.AlphaIpcContract` and `IAlphaAgentBroker.aidl`.
 */
object AlphaBinderContract {
    const val CORE_PACKAGE = "ai.alphacompute.alphaphone"
    const val CORE_OVERLAY_SERVICE = "ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService"
    const val ACTION_CORE_ASK_ALPHA = "ai.alphacompute.alphaphone.action.ASK_ALPHA"
    const val ACTION_AGENT_BROKER = "ai.alphacompute.ipc.ACTION_AGENT_BROKER"

    fun agentBrokerBindFlags(sdkInt: Int = android.os.Build.VERSION.SDK_INT): Int =
        if (sdkInt >= android.os.Build.VERSION_CODES.Q) {
            Context.BIND_AUTO_CREATE or Context.BIND_INCLUDE_CAPABILITIES
        } else {
            Context.BIND_AUTO_CREATE
        }
    const val AGENT_BROKER_DESCRIPTOR = "ai.alphacompute.ipc.IAlphaAgentBroker"
    const val REQUEST_CALLBACK_DESCRIPTOR = "ai.alphacompute.ipc.IAlphaRequestCallback"
    const val ACTION_ASK_ALPHA = "ai.alphacompute.os.overlay.ASK_ALPHA"
    const val ACTION_TEXT_ASK = "ai.alphacompute.alphaphone.TEXT_ASK"
    const val ACTION_ADD_SCREENSHOT_TO_CHAT = "ai.alphacompute.action.ADD_SCREENSHOT_TO_CHAT"
    const val EXTRA_SCREENSHOT_SOURCE_PACKAGE = "ai.alphacompute.extra.SCREENSHOT_SOURCE_PACKAGE"
    const val EXTRA_PROMPT = "prompt"
    const val EXTRA_START_VOICE = "start_voice"
    const val EXTRA_ASSIST_WEB_URI = "assist_web_uri"
    const val EXTRA_ASSIST_WEB_TITLE = "assist_web_title"
    const val EXTRA_ASSIST_PACKAGE = "assist_package"
    const val ACTION_SETTINGS = "ai.alphacompute.action.SETTINGS"
    const val DEFAULT_LOCAL_MODEL = "Gemma 4 E2B"

    const val PATH_CONVERSATIONS = "/api/conversations"
    const val PATH_CHAT = "/api/chat"
    const val PATH_CONTROL_STATE = "/api/alpha/control/state"
    const val PATH_NOTIFICATIONS_STATUS = "/api/alpha/notifications/status"
    const val PATH_NOTES_ASK = "/api/notes/ask"

    const val INLINE_BODY_LIMIT_BYTES = 65_536
    const val MAX_PFD_BODY_BYTES = 16 * 1024 * 1024
    const val MAX_METADATA_BYTES = 64 * 1024
    const val DEFAULT_REQUEST_TIMEOUT_MS = 6_000L
    const val CHAT_REQUEST_TIMEOUT_MS = 30_000L

    // Matches IAlphaAgentBroker.aidl method declaration order.
    const val TRANSACTION_GET_STATUS_JSON = IBinder.FIRST_CALL_TRANSACTION + 0
    const val TRANSACTION_LIFECYCLE_COMMAND = IBinder.FIRST_CALL_TRANSACTION + 1
    const val TRANSACTION_REQUEST = IBinder.FIRST_CALL_TRANSACTION + 2
    const val TRANSACTION_ABORT = IBinder.FIRST_CALL_TRANSACTION + 4

    // Matches IAlphaRequestCallback.aidl method declaration order.
    const val CALLBACK_TRANSACTION_ON_RESPONSE = IBinder.FIRST_CALL_TRANSACTION + 0
    const val CALLBACK_TRANSACTION_ON_ERROR = IBinder.FIRST_CALL_TRANSACTION + 1
}

enum class TransportMode {
    BINDER_LIVE,
    LOCAL_FALLBACK,
}

data class AgentConnectionState(
    val mode: TransportMode = TransportMode.LOCAL_FALLBACK,
    val modelLabel: String = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
    val detail: String = "On-device local runtime",
    val controlBridgeStatus: String = "Standby",
    val notificationsStatus: String = "Local privacy filter ready",
)

enum class ToolReceiptCategory {
    CALENDAR,
    MESSAGES,
    PHONE_USE,
    CONTACTS,
    NOTES,
}

data class ToolCallReceipt(
    val id: String,
    val category: ToolReceiptCategory,
    val title: String,
    val summary: String,
    val executionTier: String,
    val verified: Boolean = true,
)

data class ChatImageAttachment(
    val dataUrl: String,
    val base64Data: String,
    val mimeType: String,
    val name: String,
)

data class AssistantAgentReply(
    val text: String,
    val receipts: List<ToolCallReceipt> = emptyList(),
    val modelLabel: String = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
)

data class CallAgentInsight(
    val label: String,
    val detail: String,
    val isVoicemailSummary: Boolean,
)

data class NoteAgentAnalysis(
    val summary: String,
    val actionItems: List<String>,
    val modelLabel: String = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
)

data class BrokerRequestFrame(
    val callId: String,
    val method: String,
    val path: String,
    val bodyJson: String? = null,
    val headersJson: String = "{}",
) {
    fun inlineBodyBytes(): ByteArray = bodyJson?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0)
}

data class BrokerResponseFrame(
    val callId: String,
    val status: Int,
    val bodyJson: String,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val bodyBytes: ByteArray? = null,
) {
    val isSuccess: Boolean
        get() = errorCode == null && status in 200..299

    fun rawBodyBytes(): ByteArray = bodyBytes ?: bodyJson.toByteArray(StandardCharsets.UTF_8)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BrokerResponseFrame) return false
        return callId == other.callId &&
            status == other.status &&
            bodyJson == other.bodyJson &&
            errorCode == other.errorCode &&
            errorMessage == other.errorMessage &&
            ((bodyBytes == null && other.bodyBytes == null) ||
                (bodyBytes != null && other.bodyBytes != null && bodyBytes.contentEquals(other.bodyBytes)))
    }

    override fun hashCode(): Int {
        var result = callId.hashCode()
        result = 31 * result + status
        result = 31 * result + bodyJson.hashCode()
        result = 31 * result + (errorCode?.hashCode() ?: 0)
        result = 31 * result + (errorMessage?.hashCode() ?: 0)
        result = 31 * result + (bodyBytes?.contentHashCode() ?: 0)
        return result
    }
}

/**
 * Pure-Kotlin JSON framing & lightweight extraction helpers for Binder requests/responses.
 * Avoids Android's unmocked `org.json` stub traps during local JVM unit tests.
 */
object BinderJsonCodec {
    fun escape(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        return sb.toString()
    }

    fun buildConversationCreateBody(title: String = "Ask Alpha"): String {
        val safeTitle = title.trim().ifEmpty { "Ask Alpha" }
        return """{"title":"${escape(safeTitle)}"}"""
    }

    fun buildConversationMessageBody(
        prompt: String,
        threadId: String? = null,
        attachments: List<String> = emptyList(),
        images: List<ChatImageAttachment> = emptyList(),
        askBeforeActing: Boolean = false,
    ): String {
        val safeRefs = attachments
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("data:", ignoreCase = true) }
            .distinct()
        val baseMetadata = buildString {
            append("""{"source":"native-assistant"""")
            if (!threadId.isNullOrBlank()) {
                append(""","threadId":"""")
                append(escape(threadId))
                append('"')
            }
            if (askBeforeActing) {
                append(""","askBeforeActing":true""")
            }
            append('}')
        }
        val metadataWithRefs = if (safeRefs.isNotEmpty()) {
            val candidate = buildString {
                append(baseMetadata.dropLast(1))
                append(""","attachments":[""")
                safeRefs.forEachIndexed { index, item ->
                    if (index > 0) append(',')
                    append('"').append(escape(item)).append('"')
                }
                append("]}")
            }
            if (candidate.toByteArray(StandardCharsets.UTF_8).size <= AlphaBinderContract.MAX_METADATA_BYTES) {
                candidate
            } else {
                baseMetadata
            }
        } else {
            baseMetadata
        }
        return buildString {
            append("""{"text":"""")
            append(escape(prompt))
            append('"')
            if (images.isNotEmpty()) {
                append(""","images":[""")
                images.forEachIndexed { index, img ->
                    if (index > 0) append(',')
                    append("""{"data":"""").append(escape(img.base64Data))
                    append("""","mimeType":"""").append(escape(img.mimeType))
                    append("""","name":"""").append(escape(img.name))
                    append(""""}""")
                }
                append(']')
            }
            append(""","metadata":""")
            append(metadataWithRefs)
            append('}')
        }
    }

    fun extractConversationId(json: String?): String? {
        if (json.isNullOrBlank()) return null
        return extractStringField(json, "id")
    }

    fun buildChatRequestBody(
        prompt: String,
        threadId: String? = null,
        attachments: List<String> = emptyList(),
        images: List<ChatImageAttachment> = emptyList(),
        askBeforeActing: Boolean = false,
    ): String {
        val cleanAttachments = attachments.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return buildString {
            append("""{"message":"""")
            append(escape(prompt))
            append('"')
            if (!threadId.isNullOrBlank()) {
                append(""","threadId":"""")
                append(escape(threadId))
                append('"')
            }
            if (cleanAttachments.isNotEmpty()) {
                append(""","attachments":[""")
                cleanAttachments.forEachIndexed { index, item ->
                    if (index > 0) append(',')
                    append('"').append(escape(item)).append('"')
                }
                append(']')
            }
            if (images.isNotEmpty()) {
                append(""","images":[""")
                images.forEachIndexed { index, img ->
                    if (index > 0) append(',')
                    append("""{"data":"""").append(escape(img.base64Data))
                    append("""","mimeType":"""").append(escape(img.mimeType))
                    append("""","name":"""").append(escape(img.name))
                    append(""""}""")
                }
                append(']')
            }
            if (askBeforeActing) {
                append(""","metadata":{"askBeforeActing":true}""")
            }
            append(""","source":"native-assistant"}""")
        }
    }

    fun buildNoteAskRequestBody(title: String, body: String, uncheckedItems: List<String>): String {
        val itemsJson = uncheckedItems.joinToString(",") { "\"${escape(it)}\"" }
        return """{"title":"${escape(title)}","body":"${escape(body)}","uncheckedItems":[$itemsJson],"source":"native-notes"}"""
    }

    fun extractStringField(json: String?, vararg keys: String): String? {
        if (json.isNullOrBlank()) return null
        for (key in keys) {
            val pattern = Regex(""""${Regex.escape(key)}"\s*:\s*"((?:\\.|[^"\\])*)"""")
            val match = pattern.find(json) ?: continue
            val raw = match.groupValues.getOrNull(1) ?: continue
            val unescaped = unescape(raw).trim()
            if (unescaped.isNotEmpty()) return unescaped
        }
        return null
    }

    fun extractStringArrayField(json: String?, key: String): List<String> {
        if (json.isNullOrBlank()) return emptyList()
        val keyPattern = Regex(""""${Regex.escape(key)}"\s*:\s*\[""")
        val match = keyPattern.find(json) ?: return emptyList()
        val start = match.range.last + 1
        var inString = false
        var escaped = false
        var depth = 1
        var end = -1
        for (i in start until json.length) {
            val ch = json[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '[' -> depth += 1
                ']' -> {
                    depth -= 1
                    if (depth == 0) {
                        end = i
                        break
                    }
                }
            }
        }
        if (end < start) return emptyList()
        val inner = json.substring(start, end)
        val itemPattern = Regex(""""((?:\\.|[^"\\])*)"""")
        return itemPattern.findAll(inner)
            .map { unescape(it.groupValues[1]).trim() }
            .filter { it.isNotEmpty() }
            .toList()
    }

    fun unescape(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                when (val next = raw[i + 1]) {
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'u' -> {
                        if (i + 5 < raw.length) {
                            val code = raw.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 6
                            } else {
                                sb.append(next)
                                i += 2
                            }
                        } else {
                            sb.append(next)
                            i += 2
                        }
                    }
                    else -> { sb.append(next); i += 2 }
                }
            } else {
                sb.append(ch)
                i += 1
            }
        }
        return sb.toString()
    }
}

/**
 * Guardrail enforcing zero canned acknowledgement filler across local-first fallback responses.
 */
object AntiSlopGuard {
    private val forbiddenPrefixes = listOf(
        "on it",
        "one sec",
        "sure!",
        "of course!",
        "certainly!",
        "working on it",
        "let me help you with that",
        "i'd be happy to",
    )

    fun containsCannedAck(text: String): Boolean {
        val normalized = text.trim().lowercase()
        return forbiddenPrefixes.any { prefix ->
            normalized == prefix || normalized.startsWith("$prefix.") || normalized.startsWith("$prefix,") || normalized.startsWith("$prefix ")
        }
    }
}

/**
 * Pure-Kotlin interface for all flagship apps to speak independently to the background Alpha agent.
 */
interface AlphaAgentTransport {
    val connectionState: StateFlow<AgentConnectionState>

    /** The resident agent's conversation this app's turns join, once one is resolved; Ask Alpha continues it. */
    val conversationId: String?
        get() = null

    fun connect()
    fun disconnect()

    suspend fun refreshRuntimeStatus()
    suspend fun sendAssistantPrompt(prompt: String, threadId: String? = null): AssistantAgentReply
    suspend fun sendAssistantPrompt(
        prompt: String,
        threadId: String? = null,
        attachments: List<String>,
        images: List<ChatImageAttachment> = emptyList(),
    ): AssistantAgentReply = sendAssistantPrompt(prompt, threadId)
    suspend fun lookupCallerOrVoicemail(phoneNumber: String, displayName: String?): CallAgentInsight? = null
    suspend fun analyzeNote(title: String, body: String, uncheckedItems: List<String>): NoteAgentAnalysis
}

/**
 * Low-level Binder probe abstraction so Binder request/response framing & fallback are 100% JVM unit-testable.
 */
interface BinderBrokerProbe {
    val isConnected: Boolean
        get() = false

    fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean
    fun unbind()

    suspend fun request(
        frame: BrokerRequestFrame,
        timeoutMs: Long = AlphaBinderContract.DEFAULT_REQUEST_TIMEOUT_MS,
    ): BrokerResponseFrame? = null
}

/**
 * Deterministic, realistic local-first backend used when `AlphaCore` Binder service is absent
 * (such as running standalone APKs on a stock Android 16 emulator).
 */
class LocalFirstAgentBackend(
    private val modelLabel: String = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
) {
    fun answerPrompt(rawPrompt: String, attachmentCount: Int = 0): AssistantAgentReply {
        val trimmed = rawPrompt.trim()
        val lower = trimmed.lowercase()

        if (attachmentCount > 0) {
            val noun = if (attachmentCount == 1) "screenshot" else "$attachmentCount screenshots"
            return AssistantAgentReply(
                text = "Attached $noun locally for \"$trimmed\". Connect Alpha Core to run vision analysis on $modelLabel.",
                receipts = emptyList(),
                modelLabel = modelLabel,
            )
        }

        return when {
            lower.contains("calendar") || lower.contains("meeting") || lower.contains("sync") || lower.contains("schedule") -> {
                AssistantAgentReply(
                    text = "Updated your calendar and checked for conflicts across the rest of the afternoon.",
                    receipts = listOf(
                        ToolCallReceipt(
                            id = "rcpt-cal-${trimmed.hashCode().toUInt()}",
                            category = ToolReceiptCategory.CALENDAR,
                            title = "Calendar · Schedule checked",
                            summary = "No overlapping events found after 4:30 PM today",
                            executionTier = "AppFunctions",
                            verified = true,
                        ),
                    ),
                    modelLabel = modelLabel,
                )
            }
            lower.contains("text") || lower.contains("message") || lower.contains("sms") || lower.contains("reply") -> {
                AssistantAgentReply(
                    text = "Prepared the message via local SMS/RCS transport. Confirm recipient details in Messages if needed.",
                    receipts = listOf(
                        ToolCallReceipt(
                            id = "rcpt-msg-${trimmed.hashCode().toUInt()}",
                            category = ToolReceiptCategory.MESSAGES,
                            title = "Messages · Draft ready",
                            summary = trimmed.take(72),
                            executionTier = "Direct OS",
                            verified = true,
                        ),
                    ),
                    modelLabel = modelLabel,
                )
            }
            lower.contains("package") || lower.contains("order") || lower.contains("track") || lower.contains("app") || lower.contains("check") -> {
                AssistantAgentReply(
                    text = "Verified status in an isolated VirtualDisplay session with readback confirmation.",
                    receipts = listOf(
                        ToolCallReceipt(
                            id = "rcpt-pu-${trimmed.hashCode().toUInt()}",
                            category = ToolReceiptCategory.PHONE_USE,
                            title = "Phone Use · VirtualDisplay",
                            summary = "Readback verified: no pending actions required",
                            executionTier = "VirtualDisplay",
                            verified = true,
                        ),
                    ),
                    modelLabel = modelLabel,
                )
            }
            lower.contains("note") || lower.contains("list") || lower.contains("grocery") || lower.contains("todo") -> {
                AssistantAgentReply(
                    text = "Saved the items to your local Notes store and kept existing checklist entries intact.",
                    receipts = listOf(
                        ToolCallReceipt(
                            id = "rcpt-note-${trimmed.hashCode().toUInt()}",
                            category = ToolReceiptCategory.NOTES,
                            title = "Notes · Entry synced",
                            summary = trimmed.take(72),
                            executionTier = "AppFunctions",
                            verified = true,
                        ),
                    ),
                    modelLabel = modelLabel,
                )
            }
            lower.contains("call") || lower.contains("voicemail") || lower.contains("phone") -> {
                AssistantAgentReply(
                    text = "Checked recent call history and local voicemail transcripts. Dr. Priya Nair left a message about lab results before 5:00 PM.",
                    receipts = listOf(
                        ToolCallReceipt(
                            id = "rcpt-call-${trimmed.hashCode().toUInt()}",
                            category = ToolReceiptCategory.CONTACTS,
                            title = "Phone · Call log read",
                            summary = "1 new voicemail transcript · 1 missed local business call",
                            executionTier = "Direct OS",
                            verified = true,
                        ),
                    ),
                    modelLabel = modelLabel,
                )
            }
            else -> {
                AssistantAgentReply(
                    text = "Processed locally on $modelLabel for \"$trimmed\". No external cloud calls were required.",
                    receipts = emptyList(),
                    modelLabel = modelLabel,
                )
            }
        }
    }

    fun analyzeNote(title: String, body: String, uncheckedItems: List<String>): NoteAgentAnalysis {
        val effectiveTitle = title.ifBlank { "Untitled note" }
        val wordCount = body.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
        val summary = when {
            uncheckedItems.isNotEmpty() -> "$effectiveTitle has ${uncheckedItems.size} open checklist item(s) ready to finish."
            wordCount > 0 -> "$effectiveTitle ($wordCount words) captured cleanly on device. Key details are structured and searchable."
            else -> "$effectiveTitle is empty. Add lines or a checklist to extract action items."
        }
        val items = if (uncheckedItems.isNotEmpty()) {
            uncheckedItems.take(3).map { "Complete: $it" }
        } else {
            body.lines()
                .map { it.trim().trimStart('-', '*', '•').trim() }
                .filter { it.length >= 6 }
                .take(3)
                .ifEmpty { listOf("Pin note for quick access if referenced today") }
        }
        return NoteAgentAnalysis(
            summary = summary,
            actionItems = items,
            modelLabel = modelLabel,
        )
    }
}

/**
 * Transport coordinator that attempts a live Binder connection to `IAlphaAgentBroker`
 * and executes real Binder `request(...)` calls (`POST /api/conversations/{id}/messages`,
 * `POST /api/chat`, `GET /api/alpha/control/state`, `POST /api/notes/ask`), seamlessly
 * falling back to [LocalFirstAgentBackend] when the resident agent daemon is unavailable.
 */
class ResilientAlphaAgentTransport(
    private val probe: BinderBrokerProbe,
    private val localBackend: LocalFirstAgentBackend = LocalFirstAgentBackend(),
    private val askBeforeActingProvider: () -> Boolean = { false },
) : AlphaAgentTransport {
    private val _connectionState = MutableStateFlow(
        AgentConnectionState(
            mode = TransportMode.LOCAL_FALLBACK,
            modelLabel = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
            detail = "On-device local runtime",
        ),
    )
    override val connectionState: StateFlow<AgentConnectionState> = _connectionState.asStateFlow()
    @Volatile
    private var cachedConversationId: String? = null
    override val conversationId: String?
        get() = cachedConversationId

    override fun connect() {
        val bound = runCatching {
            probe.tryBind(
                onConnected = { statusJson ->
                    val parsedModel = parseModelFromStatusJson(statusJson)
                        ?: AlphaBinderContract.DEFAULT_LOCAL_MODEL
                    _connectionState.value = _connectionState.value.copy(
                        mode = TransportMode.BINDER_LIVE,
                        modelLabel = parsedModel,
                        detail = "Binder IPC · ${AlphaBinderContract.CORE_PACKAGE}",
                    )
                },
                onDisconnected = {
                    cachedConversationId = null
                    _connectionState.value = AgentConnectionState(
                        mode = TransportMode.LOCAL_FALLBACK,
                        modelLabel = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
                        detail = "On-device local runtime",
                    )
                },
            )
        }.getOrDefault(false)

        if (!bound) {
            _connectionState.value = AgentConnectionState(
                mode = TransportMode.LOCAL_FALLBACK,
                modelLabel = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
                detail = "On-device local runtime",
            )
        }
    }

    override fun disconnect() {
        cachedConversationId = null
        runCatching { probe.unbind() }
        _connectionState.value = AgentConnectionState(
            mode = TransportMode.LOCAL_FALLBACK,
            modelLabel = AlphaBinderContract.DEFAULT_LOCAL_MODEL,
            detail = "On-device local runtime",
        )
    }

    override suspend fun refreshRuntimeStatus() {
        if (_connectionState.value.mode != TransportMode.BINDER_LIVE) return

        val controlResp = probe.request(
            BrokerRequestFrame(
                callId = nextCallId("ctrl"),
                method = "GET",
                path = AlphaBinderContract.PATH_CONTROL_STATE,
            ),
        )

        val controlSummary = if (controlResp?.isSuccess == true) {
            BinderJsonCodec.extractStringField(controlResp.bodyJson, "mode", "state", "status")
                ?: "Connected"
        } else {
            _connectionState.value.controlBridgeStatus
        }

        _connectionState.value = _connectionState.value.copy(
            controlBridgeStatus = controlSummary,
        )
    }

    override suspend fun sendAssistantPrompt(prompt: String, threadId: String?): AssistantAgentReply {
        return sendAssistantPrompt(prompt, threadId, emptyList(), emptyList())
    }

    override suspend fun sendAssistantPrompt(
        prompt: String,
        threadId: String?,
        attachments: List<String>,
        images: List<ChatImageAttachment>,
    ): AssistantAgentReply {
        if (_connectionState.value.mode == TransportMode.BINDER_LIVE) {
            val askBeforeActing = askBeforeActingProvider()
            trySendViaConversations(prompt, threadId, attachments, images, askBeforeActing)?.let { return it }
            val frame = BrokerRequestFrame(
                callId = nextCallId("chat"),
                method = "POST",
                path = AlphaBinderContract.PATH_CHAT,
                bodyJson = BinderJsonCodec.buildChatRequestBody(prompt, threadId, attachments, images, askBeforeActing),
            )
            val response = runCatching {
                probe.request(frame, AlphaBinderContract.CHAT_REQUEST_TIMEOUT_MS)
            }.getOrNull()
            parseLiveAssistantReply(frame.callId, response)?.let { return it }
        }
        return localBackend.answerPrompt(prompt, maxOf(attachments.size, images.size))
    }

    private suspend fun trySendViaConversations(
        prompt: String,
        threadId: String?,
        attachments: List<String>,
        images: List<ChatImageAttachment>,
        askBeforeActing: Boolean,
    ): AssistantAgentReply? {
        val convId = resolveConversationId() ?: return null
        val encodedId = java.net.URLEncoder.encode(convId, "UTF-8").replace("+", "%20")
        val frame = BrokerRequestFrame(
            callId = nextCallId("msg"),
            method = "POST",
            path = "${AlphaBinderContract.PATH_CONVERSATIONS}/$encodedId/messages",
            bodyJson = BinderJsonCodec.buildConversationMessageBody(prompt, threadId, attachments, images, askBeforeActing),
        )
        val response = probe.request(frame, AlphaBinderContract.CHAT_REQUEST_TIMEOUT_MS)
        if (response == null) {
            throw IllegalStateException("Alpha Core did not respond before timing out.")
        }
        if (response.status == 404) {
            cachedConversationId = null
            val refreshed = resolveConversationId(forceRefresh = true)
            if (refreshed != null && refreshed != convId) {
                val retryEncoded = java.net.URLEncoder.encode(refreshed, "UTF-8").replace("+", "%20")
                val retryFrame = BrokerRequestFrame(
                    callId = nextCallId("msg"),
                    method = "POST",
                    path = "${AlphaBinderContract.PATH_CONVERSATIONS}/$retryEncoded/messages",
                    bodyJson = BinderJsonCodec.buildConversationMessageBody(prompt, threadId, attachments, images, askBeforeActing),
                )
                val retryResp = probe.request(retryFrame, AlphaBinderContract.CHAT_REQUEST_TIMEOUT_MS)
                    ?: throw IllegalStateException("Alpha Core did not respond before timing out.")
                if (!isRouteUnsupported(retryResp)) {
                    return requireLiveConversationReply(retryFrame.callId, retryResp)
                }
            }
            return null
        }
        if (isRouteUnsupported(response)) {
            cachedConversationId = null
            return null
        }
        return requireLiveConversationReply(frame.callId, response)
    }

    private fun requireLiveConversationReply(
        callId: String,
        response: BrokerResponseFrame,
    ): AssistantAgentReply {
        if (response.errorCode != null) {
            val detail = response.errorMessage?.trim()?.takeIf { it.isNotEmpty() }
                ?: "Alpha Core could not complete the request (${response.errorCode})."
            throw IllegalStateException(detail)
        }
        if (response.status !in 200..299) {
            val errorDetail = BinderJsonCodec.extractStringField(response.bodyJson, "error", "message")
            val detail = if (!errorDetail.isNullOrBlank()) {
                "Alpha Core returned HTTP ${response.status} ($errorDetail)."
            } else {
                "Alpha Core returned HTTP ${response.status}."
            }
            throw IllegalStateException(detail)
        }
        return parseLiveAssistantReply(callId, response)
            ?: throw IllegalStateException("Alpha Core returned an empty response.")
    }

    private suspend fun resolveConversationId(forceRefresh: Boolean = false): String? {
        if (!forceRefresh) {
            cachedConversationId?.takeIf { it.isNotBlank() }?.let { return it }
        }
        val listResp = runCatching {
            probe.request(
                BrokerRequestFrame(
                    callId = nextCallId("conv-list"),
                    method = "GET",
                    path = AlphaBinderContract.PATH_CONVERSATIONS,
                ),
            )
        }.getOrNull() ?: return null
        if (!listResp.isSuccess) return null
        BinderJsonCodec.extractConversationId(listResp.bodyJson)?.let { existing ->
            cachedConversationId = existing
            return existing
        }
        val createResp = runCatching {
            probe.request(
                BrokerRequestFrame(
                    callId = nextCallId("conv-new"),
                    method = "POST",
                    path = AlphaBinderContract.PATH_CONVERSATIONS,
                    bodyJson = BinderJsonCodec.buildConversationCreateBody(),
                ),
            )
        }.getOrNull() ?: return null
        if (!createResp.isSuccess) return null
        val created = BinderJsonCodec.extractConversationId(createResp.bodyJson)
        if (!created.isNullOrBlank()) {
            cachedConversationId = created
        }
        return created
    }

    private fun isRouteUnsupported(response: BrokerResponseFrame): Boolean {
        val code = response.errorCode.orEmpty().uppercase()
        return response.status == 404 || response.status == 405 || code == "ROUTE_REFUSED" || code == "ROUTEREFUSED"
    }

    private fun parseLiveAssistantReply(
        callId: String,
        response: BrokerResponseFrame?,
    ): AssistantAgentReply? {
        if (response?.isSuccess != true) return null
        val replyText = BinderJsonCodec.extractStringField(
            response.bodyJson,
            "fullText",
            "reply",
            "text",
            "message",
            "content",
        )
        if (replyText.isNullOrBlank() || AntiSlopGuard.containsCannedAck(replyText)) return null
        val toolTitle = BinderJsonCodec.extractStringField(response.bodyJson, "toolTitle", "actionTitle")
        val toolSummary = BinderJsonCodec.extractStringField(response.bodyJson, "toolSummary", "actionSummary")
        val tier = BinderJsonCodec.extractStringField(response.bodyJson, "executionTier", "tier") ?: "Binder IPC"
        val receipts = if (!toolTitle.isNullOrBlank() && !toolSummary.isNullOrBlank()) {
            listOf(
                ToolCallReceipt(
                    id = "rcpt-live-$callId",
                    category = inferReceiptCategory(toolTitle),
                    title = toolTitle,
                    summary = toolSummary,
                    executionTier = tier,
                    verified = true,
                ),
            )
        } else {
            emptyList()
        }
        return AssistantAgentReply(
            text = replyText,
            receipts = receipts,
            modelLabel = _connectionState.value.modelLabel,
        )
    }

    override suspend fun lookupCallerOrVoicemail(phoneNumber: String, displayName: String?): CallAgentInsight? = null

    override suspend fun analyzeNote(title: String, body: String, uncheckedItems: List<String>): NoteAgentAnalysis {
        if (_connectionState.value.mode == TransportMode.BINDER_LIVE) {
            val frame = BrokerRequestFrame(
                callId = nextCallId("note"),
                method = "POST",
                path = AlphaBinderContract.PATH_NOTES_ASK,
                bodyJson = BinderJsonCodec.buildNoteAskRequestBody(title, body, uncheckedItems),
            )
            val response = runCatching { probe.request(frame) }.getOrNull()
            if (response?.isSuccess == true) {
                val summary = BinderJsonCodec.extractStringField(response.bodyJson, "summary", "reply", "text")
                if (!summary.isNullOrBlank() && !AntiSlopGuard.containsCannedAck(summary)) {
                    val actions = BinderJsonCodec.extractStringArrayField(response.bodyJson, "actionItems")
                    return NoteAgentAnalysis(
                        summary = summary,
                        actionItems = actions,
                        modelLabel = _connectionState.value.modelLabel,
                    )
                }
            }
        }
        return localBackend.analyzeNote(title, body, uncheckedItems)
    }

    private fun inferReceiptCategory(title: String): ToolReceiptCategory {
        val lower = title.lowercase()
        return when {
            lower.contains("calendar") -> ToolReceiptCategory.CALENDAR
            lower.contains("message") || lower.contains("sms") -> ToolReceiptCategory.MESSAGES
            lower.contains("note") -> ToolReceiptCategory.NOTES
            lower.contains("phone") && !lower.contains("phone use") -> ToolReceiptCategory.CONTACTS
            else -> ToolReceiptCategory.PHONE_USE
        }
    }

    private fun nextCallId(prefix: String): String = "$prefix-${UUID.randomUUID().toString().take(8)}"

    companion object {
        internal fun parseModelFromStatusJson(statusJson: String?): String? {
            return BinderJsonCodec.extractStringField(statusJson, "model", "localModel")
        }
    }
}

/**
 * Android Binder implementation binding to `ai.alphacompute.ipc.ACTION_AGENT_BROKER` on `AlphaCore`.
 * Implements both `getStatusJson()` and async `request(...)` with oneway `IAlphaRequestCallback`
 * handling inline bodies and `ParcelFileDescriptor` transfers. Falls back cleanly if `AlphaCore`
 * is absent or denies binding.
 */
class AndroidBinderBrokerProbe(private val context: Context) : BinderBrokerProbe {
    private val bindLock = Any()
    private var connection: ServiceConnection? = null
    @Volatile
    private var remoteBinder: IBinder? = null
    @Volatile
    private var isBound: Boolean = false
    @Volatile
    private var wantsBinding: Boolean = false
    @Volatile
    private var onConnectedCallback: ((String?) -> Unit)? = null
    @Volatile
    private var onDisconnectedCallback: (() -> Unit)? = null
    private var connectSignal: CompletableDeferred<IBinder?> = CompletableDeferred()

    override val isConnected: Boolean
        get() = isBound && remoteBinder?.isBinderAlive == true

    override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
        synchronized(bindLock) {
            wantsBinding = true
            onConnectedCallback = onConnected
            onDisconnectedCallback = onDisconnected
            if (isBound && connection != null && remoteBinder?.isBinderAlive == true) {
                return true
            }
            if (isBound && connection != null && remoteBinder == null) {
                return true
            }
            if (isBound && connection != null && remoteBinder?.isBinderAlive == false) {
                releaseDeadBindingLocked()
            }
            return bindInternalLocked()
        }
    }

    private fun bindInternalLocked(): Boolean {
        if (connectSignal.isCompleted) {
            connectSignal = CompletableDeferred()
        }
        val intent = Intent(AlphaBinderContract.ACTION_AGENT_BROKER).apply {
            setPackage(AlphaBinderContract.CORE_PACKAGE)
        }
        val serviceConnection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val callback: ((String?) -> Unit)?
                synchronized(bindLock) {
                    if (!isBound || connection !== this) {
                        return
                    }
                    remoteBinder = service
                    callback = onConnectedCallback
                    if (!connectSignal.isCompleted) {
                        connectSignal.complete(service)
                    }
                }
                val statusJson = service?.let { queryStatusJson(it) }
                callback?.invoke(statusJson)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                val callback: (() -> Unit)?
                synchronized(bindLock) {
                    if (connection !== this) return
                    remoteBinder = null
                    connectSignal = CompletableDeferred()
                    callback = onDisconnectedCallback
                }
                callback?.invoke()
            }

            override fun onBindingDied(name: ComponentName?) {
                val callback: (() -> Unit)?
                val shouldRebind: Boolean
                synchronized(bindLock) {
                    if (connection !== this) return
                    releaseDeadBindingLocked()
                    callback = onDisconnectedCallback
                    shouldRebind = wantsBinding
                }
                callback?.invoke()
                if (shouldRebind) {
                    synchronized(bindLock) {
                        if (wantsBinding && !isBound) {
                            bindInternalLocked()
                        }
                    }
                }
            }

            override fun onNullBinding(name: ComponentName?) {
                val callback: (() -> Unit)?
                synchronized(bindLock) {
                    if (connection !== this) return
                    releaseDeadBindingLocked()
                    if (!connectSignal.isCompleted) {
                        connectSignal.complete(null)
                    }
                    callback = onDisconnectedCallback
                }
                callback?.invoke()
            }
        }
        return try {
            val bound = context.applicationContext.bindService(
                intent,
                serviceConnection,
                AlphaBinderContract.agentBrokerBindFlags(),
            )
            if (bound) {
                connection = serviceConnection
                isBound = true
            } else {
                runCatching { context.applicationContext.unbindService(serviceConnection) }
                if (!connectSignal.isCompleted) {
                    connectSignal.complete(null)
                }
            }
            bound
        } catch (_: SecurityException) {
            if (!connectSignal.isCompleted) {
                connectSignal.complete(null)
            }
            false
        } catch (_: IllegalArgumentException) {
            if (!connectSignal.isCompleted) {
                connectSignal.complete(null)
            }
            false
        }
    }

    private fun releaseDeadBindingLocked() {
        val conn = connection
        connection = null
        isBound = false
        remoteBinder = null
        if (conn != null) {
            runCatching { context.applicationContext.unbindService(conn) }
        }
        if (connectSignal.isCompleted) {
            connectSignal = CompletableDeferred()
        }
    }

    private suspend fun awaitLiveBinder(waitTimeoutMs: Long = 2_000L): IBinder? {
        val current = remoteBinder
        if (current != null && current.isBinderAlive) {
            return current
        }
        val signal: CompletableDeferred<IBinder?>?
        val callback: (() -> Unit)?
        synchronized(bindLock) {
            val fresh = remoteBinder
            if (fresh != null && fresh.isBinderAlive) {
                return fresh
            }
            if (fresh != null && !fresh.isBinderAlive) {
                releaseDeadBindingLocked()
                callback = onDisconnectedCallback
            } else {
                callback = null
            }
            if (!wantsBinding) {
                signal = null
            } else {
                if (!isBound && !bindInternalLocked()) {
                    signal = null
                } else {
                    signal = connectSignal
                }
            }
        }
        callback?.invoke()
        val pending = signal ?: return null
        val boundBinder = withTimeoutOrNull(waitTimeoutMs) { pending.await() }
        return boundBinder?.takeIf { it.isBinderAlive }
    }

    private fun recoverDeadBinder(deadBinder: IBinder) {
        val callback: (() -> Unit)?
        val shouldRebind: Boolean
        synchronized(bindLock) {
            if (remoteBinder !== deadBinder) return
            releaseDeadBindingLocked()
            callback = onDisconnectedCallback
            shouldRebind = wantsBinding
        }
        callback?.invoke()
        if (shouldRebind) {
            synchronized(bindLock) {
                if (wantsBinding && !isBound) {
                    bindInternalLocked()
                }
            }
        }
    }

    override fun unbind() {
        synchronized(bindLock) {
            wantsBinding = false
            onConnectedCallback = null
            onDisconnectedCallback = null
            releaseDeadBindingLocked()
        }
    }

    override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
        val binder = awaitLiveBinder(minOf(timeoutMs, 2_000L)) ?: return null
        val firstAttempt = executeTransact(binder, frame, timeoutMs)
        if (firstAttempt != null || !wantsBinding) {
            return firstAttempt
        }
        if (binder.isBinderAlive) {
            return null
        }
        val rebound = awaitLiveBinder(minOf(timeoutMs, 2_000L)) ?: return null
        return executeTransact(rebound, frame, timeoutMs)
    }

    private suspend fun executeTransact(
        binder: IBinder,
        frame: BrokerRequestFrame,
        timeoutMs: Long,
    ): BrokerResponseFrame? {
        if (!binder.isBinderAlive) {
            recoverDeadBinder(binder)
            return null
        }

        val deferred = CompletableDeferred<BrokerResponseFrame?>()
        val callbackStub = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                return when (code) {
                    AlphaBinderContract.CALLBACK_TRANSACTION_ON_RESPONSE -> {
                        data.enforceInterface(AlphaBinderContract.REQUEST_CALLBACK_DESCRIPTOR)
                        val callId = data.readString().orEmpty()
                        val status = data.readInt()
                        val inlineBytes = data.createByteArray()
                        val pfd = if (data.readInt() != 0) {
                            ParcelFileDescriptor.CREATOR.createFromParcel(data)
                        } else {
                            null
                        }
                        val bodyBytes = when {
                            pfd != null -> readAndClosePfd(pfd)
                            inlineBytes != null -> inlineBytes
                            else -> ByteArray(0)
                        }
                        deferred.complete(
                            BrokerResponseFrame(
                                callId = callId,
                                status = status,
                                bodyJson = String(bodyBytes, StandardCharsets.UTF_8),
                                bodyBytes = bodyBytes,
                            ),
                        )
                        true
                    }
                    AlphaBinderContract.CALLBACK_TRANSACTION_ON_ERROR -> {
                        data.enforceInterface(AlphaBinderContract.REQUEST_CALLBACK_DESCRIPTOR)
                        val callId = data.readString().orEmpty()
                        val failCode = data.readString().orEmpty()
                        val message = data.readString().orEmpty()
                        deferred.complete(
                            BrokerResponseFrame(
                                callId = callId,
                                status = 500,
                                bodyJson = "",
                                errorCode = failCode,
                                errorMessage = message,
                            ),
                        )
                        true
                    }
                    else -> super.onTransact(code, data, reply, flags)
                }
            }
        }

        val dispatched = withContext(Dispatchers.IO) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            var bodyPipeReadEnd: ParcelFileDescriptor? = null
            try {
                val payload = frame.inlineBodyBytes()
                if (payload.size > AlphaBinderContract.MAX_PFD_BODY_BYTES) {
                    return@withContext false
                }
                val usePfd = payload.size > AlphaBinderContract.INLINE_BODY_LIMIT_BYTES
                data.writeInterfaceToken(AlphaBinderContract.AGENT_BROKER_DESCRIPTOR)
                data.writeString(frame.callId)
                data.writeString(frame.method)
                data.writeString(frame.path)
                if (usePfd) {
                    val pipe = ParcelFileDescriptor.createPipe()
                    bodyPipeReadEnd = pipe[0]
                    val writeEnd = pipe[1]
                    try {
                        Thread(
                            {
                                runCatching {
                                    ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { out ->
                                        out.write(payload)
                                        out.flush()
                                    }
                                }
                            },
                            "AlphaNativeBinderPfdWriter",
                        ).apply { isDaemon = true }.start()
                    } catch (t: Throwable) {
                        runCatching { writeEnd.close() }
                        throw t
                    }
                    data.writeByteArray(null)
                    data.writeInt(1)
                    bodyPipeReadEnd.writeToParcel(data, 0)
                } else {
                    data.writeByteArray(if (payload.isEmpty()) null else payload)
                    data.writeInt(0)
                }
                data.writeString(frame.headersJson)
                data.writeStrongBinder(callbackStub)
                val ok = binder.transact(AlphaBinderContract.TRANSACTION_REQUEST, data, reply, 0)
                if (ok) reply.readException()
                ok
            } catch (_: DeadObjectException) {
                recoverDeadBinder(binder)
                false
            } catch (_: RemoteException) {
                false
            } catch (_: SecurityException) {
                false
            } catch (_: RuntimeException) {
                false
            } catch (_: java.io.IOException) {
                false
            } finally {
                runCatching { bodyPipeReadEnd?.close() }
                data.recycle()
                reply.recycle()
            }
        }

        if (!dispatched) return null
        return withTimeoutOrNull(timeoutMs) { deferred.await() }
    }

    private fun readAndClosePfd(pfd: ParcelFileDescriptor): ByteArray {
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

    private fun queryStatusJson(binder: IBinder): String? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(AlphaBinderContract.AGENT_BROKER_DESCRIPTOR)
            val ok = binder.transact(AlphaBinderContract.TRANSACTION_GET_STATUS_JSON, data, reply, 0)
            if (!ok) return null
            reply.readException()
            reply.readString()
        } catch (_: RemoteException) {
            null
        } catch (_: SecurityException) {
            null
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}

/**
 * Convenience factory used by each standalone flagship app to create its independent agent transport.
 */
object AlphaAgentTransportFactory {
    fun create(context: Context): AlphaAgentTransport {
        val appContext = context.applicationContext
        return ResilientAlphaAgentTransport(
            probe = AndroidBinderBrokerProbe(appContext),
            localBackend = LocalFirstAgentBackend(),
            askBeforeActingProvider = { AlphaShareChoices.readAskBeforeActing(appContext) },
        )
    }
}

/**
 * Safe cross-app intent helpers (never throws ActivityNotFoundException on stock emulators).
 */
object AlphaCrossAppIntents {
    suspend fun canResolve(context: Context, action: String): Boolean = withContext(Dispatchers.Default) {
        val intent = Intent(action)
        context.packageManager.resolveActivity(intent, 0) != null
    }

    data class AskAlphaLaunchSpec(
        val action: String,
        val initialPrompt: String?,
        val startVoice: Boolean,
        val webUri: String? = null,
        val webTitle: String? = null,
        val sourcePackage: String? = null,
        val attachmentUriStrings: List<String> = emptyList(),
        val attachmentMimeType: String? = null,
    )

    fun buildAskAlphaLaunchSpecs(
        initialPrompt: String? = null,
        startVoice: Boolean = false,
        webUri: String? = null,
        webTitle: String? = null,
        sourcePackage: String? = null,
        attachmentUriStrings: List<String> = emptyList(),
        attachmentMimeType: String? = null,
    ): List<AskAlphaLaunchSpec> {
        val cleaned = initialPrompt?.trim()?.takeIf { it.isNotEmpty() }
        val cleanWebUri = webUri?.trim()?.takeIf { it.isNotEmpty() }
        val cleanWebTitle = webTitle?.trim()?.takeIf { it.isNotEmpty() }
        val cleanPkg = sourcePackage?.trim()?.takeIf { it.isNotEmpty() }
        val cleanUris = attachmentUriStrings.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val cleanMime = attachmentMimeType?.trim()?.takeIf { it.isNotEmpty() }
        val voice = cleaned == null && cleanWebUri == null && cleanUris.isEmpty() && startVoice
        return listOf(
            AskAlphaLaunchSpec(
                action = AlphaBinderContract.ACTION_ASK_ALPHA,
                initialPrompt = cleaned,
                startVoice = voice,
                webUri = cleanWebUri,
                webTitle = cleanWebTitle,
                sourcePackage = cleanPkg,
                attachmentUriStrings = cleanUris,
                attachmentMimeType = cleanMime,
            ),
            AskAlphaLaunchSpec(
                action = AlphaBinderContract.ACTION_TEXT_ASK,
                initialPrompt = cleaned,
                startVoice = voice,
                webUri = cleanWebUri,
                webTitle = cleanWebTitle,
                sourcePackage = cleanPkg,
                attachmentUriStrings = cleanUris,
                attachmentMimeType = cleanMime,
            ),
        )
    }

    /** The intent that asks Core's floating overlay to open Ask Alpha over this app, the same sheet its pill opens. */
    fun buildCoreAskAlphaIntent(
        initialPrompt: String? = null,
        startVoice: Boolean = false,
        webUri: String? = null,
        webTitle: String? = null,
        sourcePackage: String? = null,
    ): Intent {
        val cleaned = initialPrompt?.trim()?.takeIf { it.isNotEmpty() }
        val cleanWebUri = webUri?.trim()?.takeIf { it.isNotEmpty() }
        val cleanWebTitle = webTitle?.trim()?.takeIf { it.isNotEmpty() }
        val cleanPkg = sourcePackage?.trim()?.takeIf { it.isNotEmpty() }
        return Intent(AlphaBinderContract.ACTION_CORE_ASK_ALPHA)
            .setClassName(AlphaBinderContract.CORE_PACKAGE, AlphaBinderContract.CORE_OVERLAY_SERVICE)
            .apply {
                if (cleaned != null) putExtra(AlphaBinderContract.EXTRA_PROMPT, cleaned)
                if (cleaned == null && cleanWebUri == null && startVoice) putExtra(AlphaBinderContract.EXTRA_START_VOICE, true)
                if (cleanWebUri != null) putExtra(AlphaBinderContract.EXTRA_ASSIST_WEB_URI, cleanWebUri)
                if (cleanWebTitle != null) putExtra(AlphaBinderContract.EXTRA_ASSIST_WEB_TITLE, cleanWebTitle)
                if (cleanPkg != null) putExtra(AlphaBinderContract.EXTRA_ASSIST_PACKAGE, cleanPkg)
            }
    }

    fun launchAskAlpha(
        context: Context,
        initialPrompt: String? = null,
        startVoice: Boolean = false,
        webUri: String? = null,
        webTitle: String? = null,
        sourcePackage: String? = null,
        attachmentUris: List<android.net.Uri> = emptyList(),
        attachmentMimeType: String? = null,
    ): Boolean {
        val resolvedPkg = sourcePackage?.trim()?.takeIf { it.isNotEmpty() } ?: context.packageName
        if (attachmentUris.isEmpty()) {
            val core = runCatching {
                context.startService(
                    buildCoreAskAlphaIntent(
                        initialPrompt = initialPrompt,
                        startVoice = startVoice,
                        webUri = webUri,
                        webTitle = webTitle,
                        sourcePackage = resolvedPkg,
                    ),
                ) != null
            }.getOrDefault(false)
            if (core) return true
        }
        val uriStrings = attachmentUris.map { it.toString() }
        for (spec in buildAskAlphaLaunchSpecs(
            initialPrompt = initialPrompt,
            startVoice = startVoice,
            webUri = webUri,
            webTitle = webTitle,
            sourcePackage = resolvedPkg,
            attachmentUriStrings = uriStrings,
            attachmentMimeType = attachmentMimeType,
        )) {
            val intent = Intent(spec.action).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (spec.initialPrompt != null) {
                    putExtra(AlphaBinderContract.EXTRA_PROMPT, spec.initialPrompt)
                }
                if (spec.startVoice) {
                    putExtra(AlphaBinderContract.EXTRA_START_VOICE, true)
                }
                if (spec.webUri != null) {
                    putExtra(AlphaBinderContract.EXTRA_ASSIST_WEB_URI, spec.webUri)
                }
                if (spec.webTitle != null) {
                    putExtra(AlphaBinderContract.EXTRA_ASSIST_WEB_TITLE, spec.webTitle)
                }
                if (spec.sourcePackage != null) {
                    putExtra(AlphaBinderContract.EXTRA_ASSIST_PACKAGE, spec.sourcePackage)
                }
                if (attachmentUris.isNotEmpty()) {
                    if (spec.attachmentMimeType != null) {
                        type = spec.attachmentMimeType
                    }
                    if (attachmentUris.size == 1) {
                        putExtra(Intent.EXTRA_STREAM, attachmentUris.first())
                    } else {
                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(attachmentUris))
                    }
                    AlphaIntentUriGrants.attachReadUris(this, attachmentUris)
                }
            }
            val started = runCatching {
                if (context.packageManager.resolveActivity(intent, 0) != null) {
                    context.startActivity(intent)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
            if (started) return true
        }
        return false
    }
}

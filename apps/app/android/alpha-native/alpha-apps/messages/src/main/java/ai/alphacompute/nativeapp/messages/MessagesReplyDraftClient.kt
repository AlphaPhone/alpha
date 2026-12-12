package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import java.util.UUID
import kotlinx.coroutines.CancellationException

sealed interface MessagesReplyDraftOutcome {
    data class Drafted(val draft: String) : MessagesReplyDraftOutcome
    data object Empty : MessagesReplyDraftOutcome
    data class Error(val message: String) : MessagesReplyDraftOutcome
}

interface MessagesReplyDraftClient {
    val isLive: Boolean
    suspend fun requestReplyDraft(thread: MessageThread): MessagesReplyDraftOutcome
}

object NoOpMessagesReplyDraftClient : MessagesReplyDraftClient {
    override val isLive: Boolean = false
    override suspend fun requestReplyDraft(thread: MessageThread): MessagesReplyDraftOutcome =
        MessagesReplyDraftOutcome.Empty
}

internal data class SanitizedReplyTurn(
    val direction: String,
    val dateMs: Long,
    val body: String,
)

internal data class PreparedReplyDraftRequest(
    val participant: String?,
    val messages: List<SanitizedReplyTurn>,
    val truncated: Boolean,
)

object MessagesReplyDraftCodec {
    const val PATH_REPLY_DRAFT = "/api/messages/reply-draft"
    const val MAX_TURNS = 20
    const val PARTICIPANT_MAX_UNITS = 128
    const val BODY_MAX_UNITS = 1600

    private val UNSAFE_PARTICIPANT_CHARS = Regex("[\\u0000-\\u001F\\u007F-\\u009F\\u202A-\\u202E\\u2066-\\u2069]")
    private val UNSAFE_BODY_CHARS = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F-\\u009F\\u202A-\\u202E\\u2066-\\u2069]")

    fun sanitizeParticipant(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = stripLoneSurrogates(raw.replace(UNSAFE_PARTICIPANT_CHARS, " "))
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return null
        return capUtf16(cleaned, PARTICIPANT_MAX_UNITS).trimEnd().takeIf { it.isNotEmpty() }
    }

    fun sanitizeBody(raw: String): String {
        val cleaned = stripLoneSurrogates(raw.replace(UNSAFE_BODY_CHARS, ""))
        return capUtf16(cleaned, BODY_MAX_UNITS)
    }

    fun canDraftForThread(thread: MessageThread): Boolean {
        return prepareRequest(thread) != null
    }

    internal fun prepareRequest(thread: MessageThread): PreparedReplyDraftRequest? {
        if (MessagesOrganizer.looksLikeSensitiveOtp(thread)) return null
        val baseEpochMs = if (thread.lastUpdatedEpochSec > 0L) {
            thread.lastUpdatedEpochSec * 1_000L
        } else {
            System.currentTimeMillis()
        }
        val indexedSanitized = thread.messages.mapIndexedNotNull { index, msg ->
            val sanitized = sanitizeBody(msg.body)
            if (sanitized.isBlank()) return@mapIndexedNotNull null
            val rawDate = if (msg.timestampEpochMs > 0L) {
                msg.timestampEpochMs
            } else {
                (baseEpochMs - (thread.messages.size - 1 - index) * 60_000L).coerceAtLeast(1L)
            }
            Triple(index, rawDate, Pair(if (msg.fromMe) "out" else "in", sanitized))
        }
        if (indexedSanitized.isEmpty()) return null

        val ordered = indexedSanitized.sortedWith(compareBy<Triple<Int, Long, Pair<String, String>>> { it.second }.thenBy { it.first })
        var prevDateMs = 0L
        val monotonic = ordered.map { (_, rawDate, pair) ->
            val clamped = maxOf(prevDateMs, rawDate.coerceAtLeast(0L))
            prevDateMs = clamped
            SanitizedReplyTurn(
                direction = pair.first,
                dateMs = clamped,
                body = pair.second,
            )
        }
        val tail = monotonic.takeLast(MAX_TURNS)
        if (tail.isEmpty() || tail.last().direction != "in") return null
        val participant = sanitizeParticipant(thread.senderName)
        val shortCode = thread.phoneNumber.count(Char::isDigit) in 3..6
        if ((participant != null && MessagesOrganizer.containsCredential(participant)) ||
            tail.any { MessagesOrganizer.containsCredential(it.body, shortCode) }
        ) return null

        return PreparedReplyDraftRequest(
            participant = participant,
            messages = tail,
            truncated = monotonic.size > tail.size,
        )
    }

    fun encodeRequestBody(thread: MessageThread): String? {
        val prepared = prepareRequest(thread) ?: return null
        return encodePrepared(prepared)
    }

    internal fun encodePrepared(prepared: PreparedReplyDraftRequest): String = buildString {
        append("""{"participant":""")
        if (prepared.participant == null) {
            append("null")
        } else {
            append('"').append(BinderJsonCodec.escape(prepared.participant)).append('"')
        }
        append(""","messages":[""")
        prepared.messages.forEachIndexed { index, turn ->
            if (index > 0) append(',')
            append("""{"direction":"${turn.direction}","date":${turn.dateMs},"body":"""")
            append(BinderJsonCodec.escape(turn.body))
            append(""""}""")
        }
        append("""],"truncated":${prepared.truncated}}""")
    }

    fun parseDraftResponse(bodyJson: String?): String? {
        if (bodyJson.isNullOrBlank()) return null
        return BinderJsonCodec.extractStringField(bodyJson, "draft")?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun capUtf16(text: String, maxUnits: Int): String {
        if (text.length <= maxUnits) return text
        val cut = text.substring(0, maxUnits)
        return if (cut.isNotEmpty() && Character.isHighSurrogate(cut.last())) {
            cut.dropLast(1)
        } else {
            cut
        }
    }

    private fun stripLoneSurrogates(input: String): String {
        val out = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            when {
                Character.isHighSurrogate(ch) -> {
                    if (i + 1 < input.length && Character.isLowSurrogate(input[i + 1])) {
                        out.append(ch).append(input[i + 1])
                        i += 2
                    } else {
                        i += 1
                    }
                }
                Character.isLowSurrogate(ch) -> i += 1
                else -> {
                    out.append(ch)
                    i += 1
                }
            }
        }
        return out.toString()
    }
}

class BinderMessagesReplyDraftClient(
    private val probe: BinderBrokerProbe,
) : MessagesReplyDraftClient {
    override val isLive: Boolean
        get() = probe.isConnected && probe.ownerSession.value != null

    override suspend fun requestReplyDraft(thread: MessageThread): MessagesReplyDraftOutcome {
        val prepared = MessagesReplyDraftCodec.prepareRequest(thread)
            ?: return MessagesReplyDraftOutcome.Empty
        if (!probe.isConnected) {
            return MessagesReplyDraftOutcome.Error("Alpha Agent is offline.")
        }
        val session = probe.ownerSession.value ?: return MessagesReplyDraftOutcome.Error("Alpha is connecting.")
        val response = try {
            probe.forSession(session).request(
                BrokerRequestFrame(
                    callId = "msg-draft-${UUID.randomUUID().toString().take(8)}",
                    method = "POST",
                    path = MessagesReplyDraftCodec.PATH_REPLY_DRAFT,
                    bodyJson = MessagesReplyDraftCodec.encodePrepared(prepared),
                ),
                timeoutMs = AlphaBinderContract.CHAT_REQUEST_TIMEOUT_MS,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return MessagesReplyDraftOutcome.Error("Could not reach Alpha Agent.")

        if (!response.isSuccess) {
            return MessagesReplyDraftOutcome.Error(
                response.errorMessage?.takeIf { it.isNotBlank() } ?: "Reply drafting unavailable.",
            )
        }
        val draft = MessagesReplyDraftCodec.parseDraftResponse(response.bodyJson)
        return if (draft != null) {
            MessagesReplyDraftOutcome.Drafted(draft)
        } else {
            MessagesReplyDraftOutcome.Empty
        }
    }
}

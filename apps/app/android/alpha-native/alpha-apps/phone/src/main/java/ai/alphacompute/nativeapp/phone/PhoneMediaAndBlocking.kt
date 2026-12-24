package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.canonicalPhoneKey
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import android.content.ContentValues
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.provider.BlockedNumberContract
import androidx.core.content.edit
import androidx.core.net.toUri
import java.util.Locale

data class RawVoicemailRow(
    val id: String,
    val number: String,
    val dateEpochMs: Long,
    val durationSec: Long,
    val transcription: String? = null,
    val contentUri: String? = null,
    val hasContent: Boolean = false,
    val isRead: Boolean = false,
    val sourcePackage: String? = null,
)

data class VoicemailEntry(
    val id: String,
    val contactId: String?,
    val displayName: String?,
    val phoneNumber: String,
    val groupLabel: String,
    val timeLabel: String,
    val durationSec: Long,
    val durationLabel: String,
    val transcript: String? = null,
    val contentUri: String? = null,
    val hasAudioContent: Boolean = false,
    val isRead: Boolean = false,
    val sourcePackage: String? = null,
) {
    internal val title: String
        get() = displayName ?: phoneNumber.ifBlank { UNKNOWN_CALLER }

    internal fun isSameVoicemail(other: VoicemailEntry): Boolean =
        id == other.id && contentUri == other.contentUri && phoneNumber == other.phoneNumber
}

data class VoicemailPlaybackState(
    val voicemailId: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speakerOn: Boolean = false,
)

enum class BlockedNumberSource {
    SYSTEM,
    LOCAL,
}

data class BlockedNumberEntry(
    val id: String,
    val phoneNumber: String,
    val normalizedDigits: String,
    val label: String? = null,
    val source: BlockedNumberSource = BlockedNumberSource.LOCAL,
)

object PhoneBlockingUtils {
    fun normalizeDigits(phoneNumber: String): String = canonicalPhoneKey(phoneNumber).orEmpty()

    fun numbersMatch(first: String, second: String): Boolean {
        val target = normalizeDigits(first)
        return target.isNotEmpty() && target == normalizeDigits(second)
    }

    fun isBlocked(phoneNumber: String, blocked: List<BlockedNumberEntry>): Boolean {
        val norm = normalizeDigits(phoneNumber)
        if (norm.isEmpty()) return false
        return blocked.any { entry -> numbersMatch(norm, entry.normalizedDigits) }
    }

    fun formatPlaybackMs(durationMs: Long): String {
        val totalSec = (durationMs.coerceAtLeast(0L) / 1000L)
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return String.format(Locale.US, "%d:%02d", mins, secs)
    }

    fun serializeLocalBlocked(entries: List<BlockedNumberEntry>): String {
        val objects = entries.map { entry ->
            val fields = buildList {
                add(""""id":"${BinderJsonCodec.escape(entry.id)}"""")
                add(""""phoneNumber":"${BinderJsonCodec.escape(entry.phoneNumber)}"""")
                add(""""normalizedDigits":"${BinderJsonCodec.escape(entry.normalizedDigits)}"""")
                if (!entry.label.isNullOrBlank()) {
                    add(""""label":"${BinderJsonCodec.escape(entry.label)}"""")
                }
            }
            "{${fields.joinToString(",")}}"
        }
        return "[${objects.joinToString(",")}]"
    }

    fun deserializeLocalBlocked(raw: String): List<BlockedNumberEntry> {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) return emptyList()
        val inner = trimmed.substring(1, trimmed.length - 1).trim()
        if (inner.isEmpty()) return emptyList()

        val objects = splitTopLevelJsonObjects(inner)
        return objects.mapNotNull { obj ->
            val number = BinderJsonCodec.extractStringField(obj, "phoneNumber")?.trim().orEmpty()
            val normalized = BinderJsonCodec.extractStringField(obj, "normalizedDigits")
                ?.takeIf { it.isNotBlank() }
                ?: normalizeDigits(number)
            if (normalized.isEmpty()) return@mapNotNull null
            val id = BinderJsonCodec.extractStringField(obj, "id")?.takeIf { it.isNotBlank() }
                ?: "local-$normalized"
            val label = BinderJsonCodec.extractStringField(obj, "label")?.trim()?.takeIf { it.isNotEmpty() }
            BlockedNumberEntry(
                id = id,
                phoneNumber = number.ifEmpty { T9DialMatcher.formatDialNumber(normalized) },
                normalizedDigits = normalized,
                label = label,
                source = BlockedNumberSource.LOCAL,
            )
        }
    }

    private fun splitTopLevelJsonObjects(content: String): List<String> {
        val result = mutableListOf<String>()
        var depth = 0
        var inString = false
        var escaped = false
        var start = -1
        for (i in content.indices) {
            val ch = content[i]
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
                '{' -> {
                    if (depth == 0) start = i
                    depth += 1
                }
                '}' -> {
                    depth -= 1
                    if (depth == 0 && start >= 0) {
                        result += content.substring(start, i + 1)
                        start = -1
                    }
                }
            }
        }
        return result
    }
}

interface BlockedNumbersStore {
    fun canUseSystemBlocking(): Boolean
    fun readBlockedNumbers(): List<BlockedNumberEntry>
    fun blockNumber(phoneNumber: String, label: String? = null): Boolean
    fun unblockNumber(phoneNumber: String): Boolean
}

class InMemoryBlockedNumbersStore(
    private val systemCapable: Boolean = false,
    initialBlocked: List<BlockedNumberEntry> = emptyList(),
) : BlockedNumbersStore {
    private val entries = initialBlocked.toMutableList()

    override fun canUseSystemBlocking(): Boolean = systemCapable

    override fun readBlockedNumbers(): List<BlockedNumberEntry> = entries.toList()

    override fun blockNumber(phoneNumber: String, label: String?): Boolean {
        val normalized = PhoneBlockingUtils.normalizeDigits(phoneNumber)
        if (normalized.length < 3) return false
        if (entries.any { PhoneBlockingUtils.numbersMatch(it.normalizedDigits, normalized) }) {
            return true
        }
        val source = if (systemCapable) BlockedNumberSource.SYSTEM else BlockedNumberSource.LOCAL
        val formatted = T9DialMatcher.formatDialNumber(phoneNumber.trim())
        entries.add(
            0,
            BlockedNumberEntry(
                id = "${source.name.lowercase(Locale.ROOT)}-$normalized",
                phoneNumber = formatted.ifEmpty { phoneNumber.trim() },
                normalizedDigits = normalized,
                label = label?.trim()?.takeIf { it.isNotEmpty() },
                source = source,
            ),
        )
        return true
    }

    override fun unblockNumber(phoneNumber: String): Boolean {
        val normalized = PhoneBlockingUtils.normalizeDigits(phoneNumber)
        if (normalized.isEmpty()) return false
        return entries.removeAll { PhoneBlockingUtils.numbersMatch(it.normalizedDigits, normalized) }
    }
}

class AndroidBlockedNumbersStore(context: Context) : BlockedNumbersStore {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun canUseSystemBlocking(): Boolean {
        return runCatching {
            BlockedNumberContract.canCurrentUserBlockNumbers(appContext)
        }.getOrDefault(false)
    }

    override fun readBlockedNumbers(): List<BlockedNumberEntry> {
        val merged = LinkedHashMap<String, BlockedNumberEntry>()
        if (canUseSystemBlocking()) {
            readSystemBlockedNumbers().forEach { entry ->
                merged[entry.normalizedDigits] = entry
            }
        }
        readLocalBlockedNumbers().forEach { entry ->
            val existing = merged[entry.normalizedDigits]
            if (existing == null) {
                merged[entry.normalizedDigits] = entry
            } else if (existing.label == null && entry.label != null) {
                merged[entry.normalizedDigits] = existing.copy(label = entry.label)
            }
        }
        return merged.values.toList()
    }

    override fun blockNumber(phoneNumber: String, label: String?): Boolean {
        val trimmed = phoneNumber.trim()
        val normalized = PhoneBlockingUtils.normalizeDigits(trimmed)
        if (normalized.length < 3) return false
        val formatted = T9DialMatcher.formatDialNumber(trimmed).ifEmpty { trimmed }
        var storedInSystem = false
        if (canUseSystemBlocking()) {
            storedInSystem = runCatching {
                val values = ContentValues().apply {
                    put(BlockedNumberContract.BlockedNumbers.COLUMN_ORIGINAL_NUMBER, trimmed)
                }
                appContext.contentResolver.insert(BlockedNumberContract.BlockedNumbers.CONTENT_URI, values) != null
            }.getOrDefault(false)
        }
        val localList = readLocalBlockedNumbers().filterNot {
            PhoneBlockingUtils.numbersMatch(it.normalizedDigits, normalized)
        }.toMutableList()
        if (!storedInSystem || !label.isNullOrBlank()) {
            localList.add(
                0,
                BlockedNumberEntry(
                    id = "local-$normalized",
                    phoneNumber = formatted,
                    normalizedDigits = normalized,
                    label = label?.trim()?.takeIf { it.isNotEmpty() },
                    source = BlockedNumberSource.LOCAL,
                ),
            )
            saveLocalBlockedNumbers(localList)
        }
        return true
    }

    override fun unblockNumber(phoneNumber: String): Boolean {
        val trimmed = phoneNumber.trim()
        val normalized = PhoneBlockingUtils.normalizeDigits(trimmed)
        if (normalized.isEmpty()) return false
        var removed = false
        if (canUseSystemBlocking()) {
            val sysRemoved = runCatching {
                val count = BlockedNumberContract.unblock(appContext, trimmed)
                if (count > 0) {
                    true
                } else {
                    val matchingRows = readSystemBlockedNumbers().filter {
                        PhoneBlockingUtils.numbersMatch(it.normalizedDigits, normalized)
                    }
                    matchingRows.any { row ->
                        val rowId = row.id.removePrefix("sys-block-").toLongOrNull()
                        if (rowId != null) {
                            appContext.contentResolver.delete(
                                BlockedNumberContract.BlockedNumbers.CONTENT_URI,
                                "${BlockedNumberContract.BlockedNumbers.COLUMN_ID} = ?",
                                arrayOf(rowId.toString()),
                            ) > 0
                        } else {
                            BlockedNumberContract.unblock(appContext, row.phoneNumber) > 0
                        }
                    }
                }
            }.getOrDefault(false)
            removed = removed || sysRemoved
        }
        val currentLocal = readLocalBlockedNumbers()
        val remainingLocal = currentLocal.filterNot {
            PhoneBlockingUtils.numbersMatch(it.normalizedDigits, normalized)
        }
        if (remainingLocal.size != currentLocal.size) {
            saveLocalBlockedNumbers(remainingLocal)
            removed = true
        }
        return removed
    }

    private fun readSystemBlockedNumbers(): List<BlockedNumberEntry> {
        val results = mutableListOf<BlockedNumberEntry>()
        val projection = arrayOf(
            BlockedNumberContract.BlockedNumbers.COLUMN_ID,
            BlockedNumberContract.BlockedNumbers.COLUMN_ORIGINAL_NUMBER,
            BlockedNumberContract.BlockedNumbers.COLUMN_E164_NUMBER,
        )
        runCatching {
            appContext.contentResolver.query(
                BlockedNumberContract.BlockedNumbers.CONTENT_URI,
                projection,
                null,
                null,
                "${BlockedNumberContract.BlockedNumbers.COLUMN_ID} DESC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(BlockedNumberContract.BlockedNumbers.COLUMN_ID)
                val origIdx = cursor.getColumnIndex(BlockedNumberContract.BlockedNumbers.COLUMN_ORIGINAL_NUMBER)
                val e164Idx = cursor.getColumnIndex(BlockedNumberContract.BlockedNumbers.COLUMN_E164_NUMBER)
                while (cursor.moveToNext()) {
                    val rowId = if (idIdx >= 0) cursor.getLong(idIdx) else -1L
                    val rawNumber = (if (origIdx >= 0) cursor.getString(origIdx) else null)
                        ?.takeIf { it.isNotBlank() }
                        ?: (if (e164Idx >= 0) cursor.getString(e164Idx) else null).orEmpty()
                    val normalized = PhoneBlockingUtils.normalizeDigits(rawNumber)
                    if (normalized.isEmpty()) continue
                    results += BlockedNumberEntry(
                        id = if (rowId >= 0L) "sys-block-$rowId" else "sys-block-$normalized",
                        phoneNumber = T9DialMatcher.formatDialNumber(rawNumber).ifEmpty { rawNumber },
                        normalizedDigits = normalized,
                        source = BlockedNumberSource.SYSTEM,
                    )
                }
            }
        }
        return results
    }

    private fun readLocalBlockedNumbers(): List<BlockedNumberEntry> {
        val raw = prefs.getString(KEY_LOCAL_BLOCKED, "").orEmpty()
        return PhoneBlockingUtils.deserializeLocalBlocked(raw)
    }

    private fun saveLocalBlockedNumbers(entries: List<BlockedNumberEntry>) {
        prefs.edit { putString(KEY_LOCAL_BLOCKED, PhoneBlockingUtils.serializeLocalBlocked(entries)) }
    }

    companion object {
        private const val PREFS_NAME = "alpha_phone_blocked_numbers"
        private const val KEY_LOCAL_BLOCKED = "local_blocked_json"
    }
}

class VoicemailAudioPlayer(context: Context) {
    private val appContext = context.applicationContext
    private var player: MediaPlayer? = null
    private var currentVoicemailId: String? = null
    private var currentContentUri: String? = null
    private var currentDurationMs: Long = 0L
    private var speakerOn: Boolean = true

    fun togglePlay(
        voicemailId: String,
        contentUri: String?,
        fallbackDurationSec: Long,
    ): VoicemailPlaybackState {
        val existing = player
        if (existing != null && currentVoicemailId == voicemailId) {
            return if (runCatching { existing.isPlaying }.getOrDefault(false)) {
                runCatching { existing.pause() }
                pollState()
            } else {
                runCatching { existing.start() }
                pollState()
            }
        }
        stop()
        if (contentUri.isNullOrBlank()) {
            return VoicemailPlaybackState(speakerOn = speakerOn)
        }
        return startFromUri(
            voicemailId = voicemailId,
            contentUri = contentUri,
            fallbackDurationMs = fallbackDurationSec.coerceAtLeast(1L) * 1000L,
            seekPositionMs = 0L,
        )
    }

    fun seekTo(voicemailId: String, positionMs: Long): VoicemailPlaybackState {
        val mp = player
        if (mp != null && currentVoicemailId == voicemailId) {
            val clamped = positionMs.coerceIn(0L, currentDurationMs.coerceAtLeast(1L)).toInt()
            runCatching { mp.seekTo(clamped) }
        }
        return pollState()
    }

    fun toggleSpeaker(): VoicemailPlaybackState {
        speakerOn = !speakerOn
        val activeId = currentVoicemailId
        val activeUri = currentContentUri
        val wasPlaying = runCatching { player?.isPlaying == true }.getOrDefault(false)
        val priorPos = runCatching { player?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)
        if (activeId != null && !activeUri.isNullOrBlank() && player != null) {
            val fallbackMs = currentDurationMs.coerceAtLeast(1000L)
            stop()
            val restarted = startFromUri(
                voicemailId = activeId,
                contentUri = activeUri,
                fallbackDurationMs = fallbackMs,
                seekPositionMs = priorPos,
                autoStart = wasPlaying,
            )
            return restarted
        }
        return pollState()
    }

    fun pollState(): VoicemailPlaybackState {
        val mp = player
        val id = currentVoicemailId
        if (mp == null || id == null) {
            return VoicemailPlaybackState(speakerOn = speakerOn)
        }
        val playing = runCatching { mp.isPlaying }.getOrDefault(false)
        val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L).coerceAtLeast(0L)
        val dur = runCatching { mp.duration.toLong() }.getOrDefault(currentDurationMs)
            .takeIf { it > 0L } ?: currentDurationMs
        return VoicemailPlaybackState(
            voicemailId = id,
            isPlaying = playing,
            positionMs = pos,
            durationMs = dur,
            speakerOn = speakerOn,
        )
    }

    fun stop() {
        val mp = player
        player = null
        currentVoicemailId = null
        currentContentUri = null
        currentDurationMs = 0L
        if (mp != null) {
            runCatching {
                if (mp.isPlaying) mp.stop()
            }
            runCatching { mp.release() }
        }
    }

    fun release() {
        stop()
    }

    private fun startFromUri(
        voicemailId: String,
        contentUri: String,
        fallbackDurationMs: Long,
        seekPositionMs: Long,
        autoStart: Boolean = true,
    ): VoicemailPlaybackState {
        return runCatching {
            val usage = if (speakerOn) {
                AudioAttributes.USAGE_MEDIA
            } else {
                AudioAttributes.USAGE_VOICE_COMMUNICATION
            }
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                setDataSource(appContext, contentUri.toUri())
                prepare()
                if (seekPositionMs > 0L) {
                    seekTo(seekPositionMs.toInt())
                }
                setOnCompletionListener {
                    runCatching { seekTo(0) }
                }
                if (autoStart) {
                    start()
                }
            }
            player = mp
            currentVoicemailId = voicemailId
            currentContentUri = contentUri
            currentDurationMs = mp.duration.toLong().takeIf { it > 0L } ?: fallbackDurationMs
            pollState()
        }.getOrElse {
            stop()
            VoicemailPlaybackState(speakerOn = speakerOn)
        }
    }
}

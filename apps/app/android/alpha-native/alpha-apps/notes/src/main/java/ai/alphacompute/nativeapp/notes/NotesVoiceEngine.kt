package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaPlatformBroker
import ai.alphacompute.ipc.IAlphaSavedNoteVisit
import ai.alphacompute.ipc.PfdStreams
import ai.alphacompute.ipc.SavedNoteSpeech
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import android.os.IBinder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

object NotesVoiceContract {
    const val TARGET_SAMPLE_RATE = 16_000
    const val MAX_WINDOW_SECONDS = 25
    const val MAX_WINDOW_PCM_BYTES = MAX_WINDOW_SECONDS * TARGET_SAMPLE_RATE * 2
    const val MAX_WAVEFORM_BARS = 44
}

sealed interface VoiceTranscriptionResult {
    data class Success(val text: String, val local: Boolean) : VoiceTranscriptionResult
    data class Unavailable(val reason: String) : VoiceTranscriptionResult
}

interface NotesVoiceTranscriber {
    suspend fun transcribeFile(filePath: String): VoiceTranscriptionResult
}

object NoOpNotesVoiceTranscriber : NotesVoiceTranscriber {
    override suspend fun transcribeFile(filePath: String): VoiceTranscriptionResult {
        return VoiceTranscriptionResult.Unavailable("Connect Alpha Core local speech to transcribe")
    }
}

object NotesTranscriptionCodec {
    fun formatDuration(durationMs: Long): String {
        val totalSeconds = (durationMs.coerceAtLeast(0L) / 1000L)
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.US, "%d:%02d", minutes, seconds)
    }

    fun normalizeAmplitude(maxAmplitude: Int): Float {
        if (maxAmplitude <= 0) return 0.08f
        val linear = (maxAmplitude.toFloat() / 24_000f).coerceIn(0f, 1f)
        return (0.08f + linear * 0.92f).coerceIn(0.08f, 1f)
    }

    fun downmixAndResampleToMono16k(
        interleavedPcm16: ShortArray,
        sampleCount: Int,
        sourceSampleRate: Int,
        channelCount: Int,
        targetSampleRate: Int = NotesVoiceContract.TARGET_SAMPLE_RATE,
    ): ByteArray {
        val safeChannels = channelCount.coerceAtLeast(1)
        val frameCount = (sampleCount.coerceAtMost(interleavedPcm16.size)) / safeChannels
        if (frameCount <= 0 || sourceSampleRate <= 0 || targetSampleRate <= 0) return ByteArray(0)

        val mono = ShortArray(frameCount)
        if (safeChannels == 1) {
            System.arraycopy(interleavedPcm16, 0, mono, 0, frameCount)
        } else {
            for (i in 0 until frameCount) {
                var sum = 0
                val base = i * safeChannels
                for (ch in 0 until safeChannels) {
                    sum += interleavedPcm16[base + ch].toInt()
                }
                mono[i] = (sum / safeChannels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }

        val resampled = if (sourceSampleRate == targetSampleRate) {
            mono
        } else {
            val outLength = ((frameCount.toLong() * targetSampleRate) / sourceSampleRate).toInt().coerceAtLeast(1)
            val out = ShortArray(outLength)
            val ratio = sourceSampleRate.toDouble() / targetSampleRate.toDouble()
            for (i in 0 until outLength) {
                val srcPos = i * ratio
                val lo = srcPos.toInt().coerceIn(0, frameCount - 1)
                val hi = (lo + 1).coerceAtMost(frameCount - 1)
                val frac = srcPos - lo
                val sample = mono[lo] * (1.0 - frac) + mono[hi] * frac
                out[i] = sample.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            out
        }

        val bytes = ByteArray(resampled.size * 2)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in resampled) {
            buffer.putShort(sample)
        }
        return bytes
    }

}

// spec/app/notes/voice.md, "The phone transcribes all the audio not yet transcribed, one request at a time, shown or not, until the owner cancels or a transcription fails"
internal class NoteSpeechWindows(
    private val current: () -> Boolean,
    private val recognize: (ByteArray) -> String?,
) : AutoCloseable {
    private val samples = ByteArray(NotesVoiceContract.MAX_WINDOW_PCM_BYTES)
    private val transcript = StringBuilder()
    private var used = 0

    fun append(bytes: ByteArray) {
        require(bytes.size % 2 == 0)
        var start = 0
        while (start < bytes.size) {
            check(current())
            val size = min(samples.size - used, bytes.size - start)
            bytes.copyInto(samples, used, start, start + size)
            start += size
            used += size
            if (used == samples.size) flush()
        }
    }

    private fun flush() {
        if (used == 0) return
        check(current())
        val wav = ByteBuffer.allocate(44 + used).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x46464952).putInt(36 + used).putInt(0x45564157)
            .putInt(0x20746d66).putInt(16).putShort(1).putShort(1)
            .putInt(16_000).putInt(32_000).putShort(2).putShort(16)
            .putInt(0x61746164).putInt(used).put(samples, 0, used).array()
        try {
            val next = checkNotNull(recognize(wav)).trim()
            check(current())
            if (next.isNotEmpty()) {
                if (transcript.isNotEmpty()) transcript.append(' ')
                transcript.append(next)
            }
        } finally {
            wav.fill(0)
            samples.fill(0, 0, used)
            used = 0
        }
    }

    fun finish(): String {
        flush()
        check(current())
        return transcript.toString()
    }

    override fun close() {
        samples.fill(0)
        transcript.clear()
    }
}

internal fun savedNoteReply(reply: String?, request: String): String? = runCatching {
    val response = JSONObject(reply ?: return null)
    if (response.opt("ok") != true) return null
    val data = response.optJSONObject("result") ?: return null
    if (data.opt("local") != true || data.opt("execution") != "device") return null
    if (data.has("requestId") && data.opt("requestId") != request) return null
    (data.opt("text") as? String)?.takeIf { it.length <= 8_000 }
}.getOrNull()

internal class LocalNoteTranscriber(
    private val context: Context,
    private val owned: File,
    private val current: () -> Boolean,
) : NotesVoiceTranscriber {
    override suspend fun transcribeFile(filePath: String): VoiceTranscriptionResult = withContext(Dispatchers.IO) {
        val unavailable = VoiceTranscriptionResult.Unavailable("Local transcription is unavailable. Try again.")
        val job = coroutineContext.job
        val connected = CompletableDeferred<IBinder?>()
        val live = AtomicBoolean(true)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                connected.complete(service.takeIf {
                    name.packageName == AlphaIpcContract.CORE_PACKAGE && AlphaCrossAppIntents.hasTrustedCore(context)
                })
            }

            override fun onServiceDisconnected(name: ComponentName) {
                live.set(false)
                connected.complete(null)
            }

            override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
            override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
        }
        var bound = false
        try {
            if (context.packageName != SavedNoteSpeech.NATIVE_PACKAGE || filePath != owned.absolutePath ||
                owned.canonicalFile != owned || !owned.isFile || !current() || !AlphaCrossAppIntents.hasTrustedCore(context)
            ) return@withContext unavailable
            val intent = Intent(AlphaIpcContract.ACTION_PLATFORM_BROKER).setPackage(AlphaIpcContract.CORE_PACKAGE)
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            if (!bound) return@withContext unavailable
            val binder = withTimeoutOrNull(5_000L) { connected.await() } ?: return@withContext unavailable
            val broker = IAlphaPlatformBroker.Stub.asInterface(binder) ?: return@withContext unavailable
            fun active() = job.isActive && live.get() && binder.isBinderAlive && current()
            val text = NoteSpeechWindows(::active) { wav ->
                val id = "notes-" + UUID.randomUUID()
                check(SavedNoteSpeech.admits(context.packageName, id, wav.size))
                val open = AtomicBoolean(true)
                val visit = object : IAlphaSavedNoteVisit.Stub() {
                    override fun current() = open.get() && active() && AlphaIpcContract.isInteractiveAndUnlocked(context)
                }
                try {
                    check(visit.current())
                    PfdStreams.pipe(wav).use { payload ->
                        val reply = broker.transcribeSavedNoteWindow(id, payload.bodyFd(), wav.size, visit)
                        check(visit.current())
                        savedNoteReply(reply, id)
                    }
                } finally {
                    open.set(false)
                }
            }.use { windows ->
                decodeRecording(owned, ::active, windows::append)
                windows.finish()
            }
            if (text.isBlank()) VoiceTranscriptionResult.Unavailable("No speech detected in this recording.")
            else VoiceTranscriptionResult.Success(text, local = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            unavailable
        } finally {
            live.set(false)
            if (bound) runCatching { context.unbindService(connection) }
        }
    }
}

private fun decodeRecording(file: File, current: () -> Boolean, append: (ByteArray) -> Unit) {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(file.absolutePath)
        var audioTrack = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val candidate = extractor.getTrackFormat(i)
            val mime = candidate.getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith("audio/")) {
                audioTrack = i
                format = candidate
                break
            }
        }
        check(audioTrack >= 0 && format != null)
        extractor.selectTrack(audioTrack)
        val mime = MediaFormat.MIMETYPE_AUDIO_AAC
        check(format.getString(MediaFormat.KEY_MIME) == mime)
        var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else {
            NotesVoiceContract.TARGET_SAMPLE_RATE
        }
        var channelCount = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else {
            1
        }

        codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val info = MediaCodec.BufferInfo()
        var sawInputEos = false
        var sawOutputEos = false

        var starved = 0
        while (!sawOutputEos) {
            check(current() && starved < 500)
            if (!sawInputEos) {
                val inputIndex = codec.dequeueInputBuffer(10_000L)
                if (inputIndex >= 0) {
                    val inputBuffer = checkNotNull(codec.getInputBuffer(inputIndex))
                    val sampleSize = extractor.readSampleData(inputBuffer, 0)
                    if (sampleSize < 0) {
                        codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        sawInputEos = true
                    } else {
                        codec.queueInputBuffer(inputIndex, 0, sampleSize, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outIndex = codec.dequeueOutputBuffer(info, 10_000L)
            when {
                outIndex >= 0 -> {
                    starved = 0
                    val samples = try {
                        check(info.size in 0..131_072 && info.size % 2 == 0)
                        check(channelCount in 1..8 && sampleRate in 8_000..192_000)
                        if (info.size > 0) {
                            val buffer = checkNotNull(codec.getOutputBuffer(outIndex))
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            ShortArray(info.size / 2).also { buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
                        } else null
                    } finally {
                        codec.releaseOutputBuffer(outIndex, false)
                    }
                    if (samples != null) {
                        val pcm = NotesTranscriptionCodec.downmixAndResampleToMono16k(samples, samples.size, sampleRate, channelCount)
                        samples.fill(0)
                        try {
                            append(pcm)
                        } finally {
                            pcm.fill(0)
                        }
                    }
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        sawOutputEos = true
                    }
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val updated = codec.outputFormat
                    check(!updated.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
                        updated.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)
                    if (updated.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = updated.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (updated.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channelCount = updated.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                }
                else -> starved++
            }
        }
    } finally {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        runCatching { extractor.release() }
    }
}

data class RecordedVoiceFile(
    val filePath: String,
    val durationMs: Long,
)

internal interface VoiceCapture {
    fun start(output: File)
    val failed: Boolean get() = false
    fun peak(): Int
    fun pause()
    fun resume()
    fun stop()
    fun release()
}

private class AndroidVoiceCapture(context: Context) : VoiceCapture {
    @Suppress("DEPRECATION")
    private val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()

    override var failed = false
        private set

    override fun start(output: File) {
        recorder.setOnErrorListener { _, _, _ -> failed = true }
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
        recorder.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
        recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        recorder.setAudioSamplingRate(NotesVoiceContract.TARGET_SAMPLE_RATE)
        recorder.setAudioChannels(1)
        recorder.setAudioEncodingBitRate(64_000)
        recorder.setOutputFile(output.absolutePath)
        recorder.prepare()
        recorder.start()
    }

    override fun peak(): Int = recorder.maxAmplitude
    override fun pause() = recorder.pause()
    override fun resume() = recorder.resume()
    override fun stop() = recorder.stop()
    override fun release() = recorder.release()
}

internal class NotesVoiceRecorder(
    private val directory: File,
    private val capture: () -> VoiceCapture,
    private val clock: () -> Long,
    private val journal: NoteJournal? = null,
) {
    constructor(context: Context, session: ResidentSession?) : this(
        File(context.filesDir, notesStorageName("voice_notes", session)),
        { AndroidVoiceCapture(context.applicationContext) },
        SystemClock::elapsedRealtime,
        NoteJournal(File(context.filesDir, notesStorageName("voice_notes", session))),
    )

    private var checkpointAt = 0L

    private companion object {
        val journalHolders = java.util.concurrent.ConcurrentHashMap<File, Any>()
    }

    private val window = Any()
    private fun claimJournal() = journalHolders.putIfAbsent(directory, window) == null
    private fun ownsJournal() = journalHolders[directory] === window
    private fun releaseJournal() {
        journalHolders.remove(directory, window)
    }

    // spec/app/notes/recording.md, "Story: Pick up a recording a crash cut off"
    fun recover(known: List<VoiceNoteClip>): InterruptedTake? {
        if (journal == null || isRecording || (!ownsJournal() && !claimJournal())) return null
        val found = journal.recover(known)
        if (found == null) releaseJournal()
        return found
    }

    fun stored(clip: VoiceNoteClip) {
        if (ownsJournal() && journal?.stored(clip) == true) releaseJournal()
    }

    fun discard(): Boolean {
        if (journal == null) return true
        if (!ownsJournal() || !journal.retire()) return false
        releaseJournal()
        return true
    }

    fun submitRecovered(): RecordedVoiceFile? {
        if (isRecording || !ownsJournal()) return null
        return runCatching { journal?.submit() }.getOrNull()
    }

    fun checkpoint(note: String): Boolean {
        val active = recorder ?: return false
        if (active.failed) return false
        val book = journal ?: return true
        return runCatching {
            book.bind(note)
            if (pausedAt == null && elapsedMs() >= checkpointAt) {
                check(book.checkpoint(false))
                checkpointAt = elapsedMs() + 25_000L
            }
            true
        }.getOrDefault(false)
    }

    private var recorder: VoiceCapture? = null
    private var activeFile: File? = null
    private var startedElapsedMs: Long = 0L
    private var pausedAt: Long? = null

    val isRecording: Boolean
        get() = recorder != null

    internal fun ownedAudio(clip: VoiceNoteClip): File? {
        if (!clip.id.matches(Regex("[A-Za-z0-9_-]{1,128}"))) return null
        return File(clip.filePath).takeIf {
            it.parentFile == directory && (it.name == "voice_" + clip.id + ".aac" || it.name == "voice_" + clip.id + ".m4a")
        }
    }

    internal fun eraseDeleted(path: String): Boolean {
        val file = File(path)
        if (file.parentFile != directory || !file.name.matches(Regex("""voice_[A-Za-z0-9_-]{1,128}\.(m4a|aac)"""))) return false
        return !file.exists() || file.delete()
    }

    fun start(clipId: String, note: String = "", recoveredMs: Long = 0): Boolean {
        if (isRecording || !clipId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) return false
        return try {
            if (!directory.isDirectory && !directory.mkdirs()) return false
            if (journal != null) {
                val acquired = if (recoveredMs > 0L) ownsJournal() else claimJournal()
                if (!acquired) return false
            }
            val output = journal?.begin(clipId, note, recoveredMs > 0L) ?: File(directory, "voice_$clipId.m4a").also {
                if (!it.createNewFile()) return false
            }
            activeFile = output
            val instance = capture()
            recorder = instance
            instance.start(output)
            startedElapsedMs = clock() - recoveredMs
            checkpointAt = recoveredMs + 25_000L
            true
        } catch (_: Exception) {
            finish(keep = false)
            if (recoveredMs == 0L) releaseJournal()
            false
        }
    }

    fun elapsedMs(): Long =
        if (isRecording) ((pausedAt ?: clock()) - startedElapsedMs).coerceAtLeast(0L) else 0L

    // spec/app/notes/recording.md, "The owner pauses and goes on, from Notes or from the notification, and a call pauses the recording"
    fun changePause(pause: Boolean): Boolean {
        val current = recorder ?: return false
        val since = pausedAt
        if (pause == (since != null)) return false
        return try {
            if (since == null) {
                current.pause()
                pausedAt = clock()
                journal?.checkpoint(false)
                checkpointAt = elapsedMs() + 25_000L
            } else {
                current.resume()
                startedElapsedMs += (clock() - since).coerceAtLeast(0L)
                pausedAt = null
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun readNormalizedAmplitude(): Float {
        val current = recorder ?: return 0.08f
        val amp = runCatching { current.peak() }.getOrDefault(0)
        return NotesTranscriptionCodec.normalizeAmplitude(amp)
    }

    fun stopAndSave(): RecordedVoiceFile? {
        if (journal != null) {
            if (!isRecording) return null
            if (finish(keep = true) == null) return null
            return submitRecovered()
        }
        val elapsed = elapsedMs()
        val file = finish(keep = true) ?: return null
        return RecordedVoiceFile(file.absolutePath, elapsed.coerceAtLeast(500L))
    }

    private fun finish(keep: Boolean): File? {
        val current = recorder
        val file = activeFile
        recorder = null
        activeFile = null
        startedElapsedMs = 0L
        pausedAt = null
        val stopped = current != null && runCatching { current.stop() }.isSuccess
        if (current != null) runCatching { current.release() }
        journal?.let { active ->
            if (file != null && keep && runCatching { active.checkpoint(stopped) }.isSuccess && stopped) return file
            return null
        }
        if (file != null && keep && stopped && runCatching { file.isFile && file.length() > 0L }.getOrDefault(false)) return file
        if (file != null) runCatching { file.delete() }
        return null
    }

    fun cancelAndDelete() {
        finish(keep = false)
    }

    fun interrupt() {
        finish(keep = true)
        releaseJournal()
    }

    fun release() {
        if (journal == null) cancelAndDelete() else interrupt()
    }
}

class NotesVoicePlayer {
    private var player: MediaPlayer? = null
    private var currentClipId: String? = null
    private var currentDurationMs: Long = 0L

    fun togglePlay(clipId: String, filePath: String, fallbackDurationMs: Long): VoicePlaybackUiState {
        val existing = player
        if (existing != null && currentClipId == clipId) {
            return if (runCatching { existing.isPlaying }.getOrDefault(false)) {
                runCatching { existing.pause() }
                pollState()
            } else {
                runCatching { existing.start() }
                pollState()
            }
        }
        stop()
        val file = File(filePath)
        if (!file.isFile || file.length() <= 0L) {
            return VoicePlaybackUiState()
        }
        return runCatching {
            val mp = MediaPlayer()
            player = mp
            mp.apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                setDataSource(filePath)
                prepare()
                setOnCompletionListener { completed ->
                    if (player === completed) runCatching { completed.seekTo(0) }
                }
                start()
            }
            currentClipId = clipId
            currentDurationMs = mp.duration.toLong().takeIf { it > 0L } ?: fallbackDurationMs
            pollState()
        }.getOrElse {
            stop()
            VoicePlaybackUiState()
        }
    }

    fun seekTo(clipId: String, positionMs: Long): VoicePlaybackUiState {
        val mp = player
        if (mp != null && currentClipId == clipId) {
            val clamped = positionMs.coerceIn(0L, currentDurationMs.coerceAtLeast(1L)).toInt()
            runCatching { mp.seekTo(clamped) }
        }
        return pollState()
    }

    fun pollState(): VoicePlaybackUiState {
        val mp = player ?: return VoicePlaybackUiState()
        val clipId = currentClipId ?: return VoicePlaybackUiState()
        val playing = runCatching { mp.isPlaying }.getOrDefault(false)
        val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L)
        val dur = runCatching { mp.duration.toLong() }.getOrDefault(currentDurationMs).coerceAtLeast(currentDurationMs)
        return VoicePlaybackUiState(
            clipId = clipId,
            isPlaying = playing,
            positionMs = pos.coerceIn(0L, dur.coerceAtLeast(1L)),
            durationMs = dur,
        )
    }

    fun stop() {
        val mp = player
        player = null
        currentClipId = null
        currentDurationMs = 0L
        if (mp != null) {
            runCatching {
                if (mp.isPlaying) mp.stop()
            }
            runCatching { mp.release() }
        }
    }

    fun release() = stop()
}

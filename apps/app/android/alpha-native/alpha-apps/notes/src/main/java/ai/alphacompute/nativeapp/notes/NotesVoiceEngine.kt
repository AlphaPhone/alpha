package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object NotesVoiceContract {
    const val PATH_TRANSCRIPTION = "/api/alpha/notes/transcription"
    const val TARGET_SAMPLE_RATE = 16_000
    const val MAX_WINDOW_SECONDS = 25
    const val MAX_WINDOW_PCM_BYTES = MAX_WINDOW_SECONDS * TARGET_SAMPLE_RATE * 2
    const val MAX_WAVEFORM_BARS = 44
    const val TRANSCRIPTION_TIMEOUT_MS = 30_000L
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

    fun chunkPcm16(
        pcmBytes: ByteArray,
        maxChunkBytes: Int = NotesVoiceContract.MAX_WINDOW_PCM_BYTES,
    ): List<ByteArray> {
        val alignedLength = pcmBytes.size - (pcmBytes.size % 2)
        if (alignedLength < 2) return emptyList()
        val safeMax = (maxChunkBytes - (maxChunkBytes % 2)).coerceAtLeast(2)
        val chunks = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < alignedLength) {
            val len = min(safeMax, alignedLength - offset)
            val slice = ByteArray(len)
            System.arraycopy(pcmBytes, offset, slice, 0, len)
            chunks += slice
            offset += len
        }
        return chunks
    }

    fun buildTranscriptionRequestBody(pcmChunk: ByteArray): String {
        val b64 = Base64.getEncoder().encodeToString(pcmChunk)
        return """{"pcm":"$b64"}"""
    }

    fun parseTranscriptionResponse(status: Int, bodyJson: String?): VoiceTranscriptionResult {
        if (status !in 200..299) {
            val code = BinderJsonCodec.extractStringField(bodyJson, "error", "message")
            val message = when (code) {
                "LOCAL_TRANSCRIPTION_BUSY" -> "Local transcription is busy. Try again in a moment."
                "LOCAL_TRANSCRIPTION_UNAVAILABLE" -> "Local speech model is unavailable on Alpha Core."
                "INVALID_NOTE_AUDIO" -> "Recording audio format could not be decoded."
                else -> code?.takeIf { it.isNotBlank() } ?: "Transcription unavailable (HTTP $status)."
            }
            return VoiceTranscriptionResult.Unavailable(message)
        }
        val text = BinderJsonCodec.extractStringField(bodyJson, "text").orEmpty().trim()
        val local = bodyJson?.contains("\"local\":true") == true
        return VoiceTranscriptionResult.Success(text = text, local = local)
    }

    fun parseWavToMono16kPcm(rawBytes: ByteArray): ByteArray? {
        if (rawBytes.size < 44) return null
        val header = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN)
        if (rawBytes[0].toInt().toChar() != 'R' ||
            rawBytes[1].toInt().toChar() != 'I' ||
            rawBytes[2].toInt().toChar() != 'F' ||
            rawBytes[3].toInt().toChar() != 'F'
        ) {
            return null
        }
        val channels = header.getShort(22).toInt()
        val sampleRate = header.getInt(24)
        val bitsPerSample = header.getShort(34).toInt()
        if (bitsPerSample != 16 || channels <= 0 || sampleRate <= 0) return null
        var offset = 12
        while (offset + 8 <= rawBytes.size) {
            val chunkId = String(rawBytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = header.getInt(offset + 4)
            val dataStart = offset + 8
            if (chunkId == "data" && chunkSize > 0 && dataStart + chunkSize <= rawBytes.size) {
                val sampleCount = chunkSize / 2
                val samples = ShortArray(sampleCount)
                val dataBuf = ByteBuffer.wrap(rawBytes, dataStart, sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until sampleCount) {
                    samples[i] = dataBuf.short
                }
                return downmixAndResampleToMono16k(samples, sampleCount, sampleRate, channels)
            }
            if (chunkSize < 0) return null
            offset = dataStart + chunkSize + (chunkSize % 2)
        }
        return null
    }
}

class BinderNotesVoiceTranscriber(
    private val probe: BinderBrokerProbe,
    private val pcmDecoder: (String) -> ByteArray? = ::decodeAndroidAudioFileToPcm16,
) : NotesVoiceTranscriber {

    override suspend fun transcribeFile(filePath: String): VoiceTranscriptionResult {
        if (!probe.isConnected) {
            return VoiceTranscriptionResult.Unavailable("Connect Alpha Core to transcribe voice recordings.")
        }
        val pcmBytes = withContext(Dispatchers.IO) {
            runCatching { pcmDecoder(filePath) }.getOrNull()
        } ?: return VoiceTranscriptionResult.Unavailable("Could not decode audio recording for transcription.")

        val chunks = NotesTranscriptionCodec.chunkPcm16(pcmBytes)
        if (chunks.isEmpty()) {
            return VoiceTranscriptionResult.Unavailable("Recording is too short to transcribe.")
        }

        val parts = mutableListOf<String>()
        var allLocal = true
        for (chunk in chunks) {
            val frame = BrokerRequestFrame(
                callId = "note-stt-${UUID.randomUUID().toString().take(8)}",
                method = "POST",
                path = NotesVoiceContract.PATH_TRANSCRIPTION,
                bodyJson = NotesTranscriptionCodec.buildTranscriptionRequestBody(chunk),
            )
            val response = try {
                probe.request(frame, NotesVoiceContract.TRANSCRIPTION_TIMEOUT_MS)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: return VoiceTranscriptionResult.Unavailable("Alpha Core transcription timed out.")

            if (response.errorCode != null) {
                return VoiceTranscriptionResult.Unavailable(
                    response.errorMessage?.takeIf { it.isNotBlank() }
                        ?: "Alpha Core could not transcribe (${response.errorCode}).",
                )
            }
            when (val parsed = NotesTranscriptionCodec.parseTranscriptionResponse(response.status, response.bodyJson)) {
                is VoiceTranscriptionResult.Unavailable -> return parsed
                is VoiceTranscriptionResult.Success -> {
                    if (parsed.text.isNotEmpty()) parts += parsed.text
                    allLocal = allLocal && parsed.local
                }
            }
        }
        val combined = parts.joinToString(" ").trim()
        if (combined.isEmpty()) {
            return VoiceTranscriptionResult.Unavailable("No speech detected in this recording.")
        }
        return VoiceTranscriptionResult.Success(text = combined, local = allLocal)
    }
}

fun decodeAndroidAudioFileToPcm16(filePath: String): ByteArray? {
    val file = File(filePath)
    if (!file.isFile || file.length() <= 0L) return null
    if (filePath.endsWith(".wav", ignoreCase = true)) {
        return NotesTranscriptionCodec.parseWavToMono16kPcm(file.readBytes())
    }

    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    return try {
        extractor.setDataSource(filePath)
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
        if (audioTrack < 0 || format == null) return null
        extractor.selectTrack(audioTrack)
        val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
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

        val rawOut = ByteArrayOutputStream()
        val info = MediaCodec.BufferInfo()
        var sawInputEos = false
        var sawOutputEos = false

        while (!sawOutputEos) {
            if (!sawInputEos) {
                val inputIndex = codec.dequeueInputBuffer(10_000L)
                if (inputIndex >= 0) {
                    val inputBuffer = codec.getInputBuffer(inputIndex)
                    val sampleSize = if (inputBuffer != null) extractor.readSampleData(inputBuffer, 0) else -1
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
                    val outBuf = codec.getOutputBuffer(outIndex)
                    if (outBuf != null && info.size > 0) {
                        val chunk = ByteArray(info.size)
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        outBuf.get(chunk)
                        rawOut.write(chunk)
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        sawOutputEos = true
                    }
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val updated = codec.outputFormat
                    if (updated.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = updated.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (updated.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channelCount = updated.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                }
            }
        }

        val pcmBytes = rawOut.toByteArray()
        val sampleCount = pcmBytes.size / 2
        if (sampleCount <= 0) return null
        val samples = ShortArray(sampleCount)
        ByteBuffer.wrap(pcmBytes, 0, sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
        NotesTranscriptionCodec.downmixAndResampleToMono16k(samples, sampleCount, sampleRate, channelCount)
    } catch (_: Throwable) {
        null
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
    fun peak(): Int
    fun pause()
    fun resume()
    fun stop()
    fun release()
}

private class AndroidVoiceCapture(context: Context) : VoiceCapture {
    @Suppress("DEPRECATION")
    private val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()

    override fun start(output: File) {
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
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
) {
    constructor(context: Context, session: ResidentSession?) : this(
        File(context.filesDir, notesStorageName("voice_notes", session)),
        { AndroidVoiceCapture(context.applicationContext) },
        SystemClock::elapsedRealtime,
    )

    private var recorder: VoiceCapture? = null
    private var activeFile: File? = null
    private var startedElapsedMs: Long = 0L
    private var pausedAt: Long? = null

    val isRecording: Boolean
        get() = recorder != null

    internal fun eraseDeleted(path: String): Boolean {
        val file = File(path)
        if (file.parentFile != directory || !file.name.matches(Regex("""voice_[A-Za-z0-9_-]{1,128}\.m4a"""))) return false
        return !file.exists() || file.delete()
    }

    fun start(clipId: String): Boolean {
        if (isRecording || !clipId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) return false
        return try {
            if (!directory.isDirectory && !directory.mkdirs()) return false
            val output = File(directory, "voice_$clipId.m4a")
            if (!output.createNewFile()) return false
            activeFile = output
            val instance = capture()
            recorder = instance
            instance.start(output)
            startedElapsedMs = clock()
            true
        } catch (_: Exception) {
            cancelAndDelete()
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
            } else {
                current.resume()
                startedElapsedMs += (clock() - since).coerceAtLeast(0L)
                pausedAt = null
            }
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    fun readNormalizedAmplitude(): Float {
        val current = recorder ?: return 0.08f
        val amp = runCatching { current.peak() }.getOrDefault(0)
        return NotesTranscriptionCodec.normalizeAmplitude(amp)
    }

    fun stopAndSave(): RecordedVoiceFile? {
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
        if (file != null && keep && stopped && runCatching { file.isFile && file.length() > 0L }.getOrDefault(false)) return file
        if (file != null) runCatching { file.delete() }
        return null
    }

    fun cancelAndDelete() {
        finish(keep = false)
    }

    fun release() = cancelAndDelete()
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

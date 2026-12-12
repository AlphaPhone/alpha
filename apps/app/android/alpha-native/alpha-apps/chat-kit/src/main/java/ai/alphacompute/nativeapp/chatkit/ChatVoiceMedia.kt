package ai.alphacompute.nativeapp.chatkit

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Callers own permission, foreground eligibility and cancellation. Recording returns AAC with ADTS framing. */
interface ChatVoiceMedia {
    suspend fun recordAac(
        stop: CompletableDeferred<Unit>,
        maxBytes: Int,
        maxDurationMs: Int,
        allowed: () -> Boolean,
        started: () -> Unit,
    ): ByteArray

    suspend fun play(bytes: ByteArray, maxDurationMs: Int, allowed: () -> Boolean)
}

class AndroidChatVoiceMedia(context: Context) : ChatVoiceMedia {
    private val app = context.applicationContext
    private val media = Mutex()

    override suspend fun recordAac(
        stop: CompletableDeferred<Unit>,
        maxBytes: Int,
        maxDurationMs: Int,
        allowed: () -> Boolean,
        started: () -> Unit,
    ): ByteArray = media.withLock {
        withContext(Dispatchers.IO) {
            val file = File.createTempFile("voice-", ".aac", app.cacheDir)
            try {
                RandomAccessFile(file, "rw").use { output ->
                    check(file.delete())
                    record(output, stop, maxBytes, maxDurationMs, allowed, started)
                    currentCoroutineContext().ensureActive()
                    val length = output.length()
                    check(length in 1L..maxBytes.toLong())
                    output.seek(0)
                    ByteArray(length.toInt()).also(output::readFully)
                }
            } finally {
                file.delete()
            }
        }
    }

    private suspend fun record(
        output: RandomAccessFile,
        stop: CompletableDeferred<Unit>,
        maxBytes: Int,
        maxDurationMs: Int,
        allowed: () -> Boolean,
        started: () -> Unit,
    ) {
        val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(app) else MediaRecorder()
        fun interrupt() {
            stop.completeExceptionally(IOException("Audio capture interrupted"))
        }
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                if (configs.any { it.isClientSilenced }) interrupt()
            }
        }
        try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioChannels(1)
            recorder.setAudioSamplingRate(44_100)
            recorder.setAudioEncodingBitRate(64_000)
            recorder.setMaxDuration(maxDurationMs + 1_000)
            recorder.setMaxFileSize(maxBytes.toLong())
            recorder.setOutputFile(output.fd)
            recorder.setOnErrorListener { _, _, _ -> interrupt() }
            recorder.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED ||
                    what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED
                ) interrupt()
            }
            recorder.registerAudioRecordingCallback(app.mainExecutor, callback)
            recorder.prepare()
            withContext(Dispatchers.Main.immediate) { check(allowed()) }
            currentCoroutineContext().ensureActive()
            recorder.start()
            withContext(Dispatchers.Main.immediate) { started() }
            withTimeoutOrNull(maxDurationMs.toLong()) { stop.await() }
            recorder.stop()
        } finally {
            runCatching { recorder.unregisterAudioRecordingCallback(callback) }
            recorder.release()
        }
    }

    override suspend fun play(bytes: ByteArray, maxDurationMs: Int, allowed: () -> Boolean) = media.withLock {
        withContext(Dispatchers.IO) {
            val audio = requireNotNull(app.getSystemService(AudioManager::class.java))
            val done = CompletableDeferred<Unit>()
            val attrs = AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .build()
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { if (it < 0) done.complete(Unit) }
                .build()
            val player = MediaPlayer()
            try {
                player.setAudioAttributes(attrs)
                player.setDataSource(ChatVoiceData(bytes))
                player.setOnCompletionListener { done.complete(Unit) }
                player.setOnErrorListener { _, _, _ -> done.completeExceptionally(IOException("Playback failed")) }
                player.prepare()
                withContext(Dispatchers.Main.immediate) { check(allowed()) }
                currentCoroutineContext().ensureActive()
                check(audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                player.start()
                withTimeout(maxDurationMs.toLong() + 1_000) { done.await() }
            } finally {
                player.release()
                audio.abandonAudioFocusRequest(focus)
            }
        }
    }
}

internal class ChatVoiceData(private val bytes: ByteArray) : MediaDataSource() {
    override fun getSize() = bytes.size.toLong()

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0 || position >= bytes.size) return -1
        val start = position.toInt()
        val count = minOf(size, bytes.size - start)
        bytes.copyInto(buffer, offset, start, start + count)
        return count
    }

    override fun close() = Unit
}

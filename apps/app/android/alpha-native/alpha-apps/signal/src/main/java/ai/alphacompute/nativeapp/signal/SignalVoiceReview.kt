package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.chatkit.ChatVoiceMedia
import android.os.SystemClock
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal const val SIGNAL_VOICE_LIMIT_MS = 90_000

internal val SignalUiState.canRecordVoice: Boolean
    get() = isLinked && !checkingIdentity && !unreachable && !linkingBusy && !reviewingAction &&
        activeChat?.canWrite == true && !sendingMessage && !draftingReply && !safetyBusy &&
        replyingToMessage == null && editingMessage == null && pendingAttachments.isEmpty()

internal sealed interface SignalVoiceStage {
    data object Starting : SignalVoiceStage
    data class Recording(val startedAt: Long) : SignalVoiceStage
    data object Finishing : SignalVoiceStage
    data class Review(
        val item: PendingSignalAttachment,
        val durationMs: Long,
        val playing: Boolean = false,
    ) : SignalVoiceStage
}

internal class SignalVoiceReview(
    private val scope: CoroutineScope,
    private val media: ChatVoiceMedia,
    private val allowed: () -> Boolean,
    private val stageAttachment: (PendingSignalAttachment) -> Boolean,
    private val report: (String) -> Unit,
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
) {
    var stage by mutableStateOf<SignalVoiceStage?>(null)
        private set

    private var operation: Job? = null
    private var finish: CompletableDeferred<Unit>? = null

    fun cancel() {
        operation?.cancel()
        operation = null
        finish = null
        stage = null
    }

    fun checkAccess(): Boolean {
        if (allowed()) return true
        cancel()
        return false
    }

    fun start() {
        if (stage != null || !checkAccess()) return
        val stop = CompletableDeferred<Unit>()
        finish = stop
        stage = SignalVoiceStage.Starting
        operation = scope.launch {
            var began: Long? = null
            try {
                val bytes = media.recordAac(stop, SignalStore.MAX_MESSAGE_ATTACHMENT_BYTES, SIGNAL_VOICE_LIMIT_MS, allowed) {
                    if (isActive && checkAccess()) {
                        val start = elapsed()
                        began = start
                        stage = SignalVoiceStage.Recording(start)
                    }
                }
                if (!isActive || !checkAccess()) return@launch
                val duration = elapsed() - checkNotNull(began)
                check(duration >= 350 && bytes.size in 8..SignalStore.MAX_MESSAGE_ATTACHMENT_BYTES)
                check(bytes[0] == 0xff.toByte() && (bytes[1].toInt() and 0xf6) == 0xf0)
                val clip = PendingSignalAttachment(
                    localId = "voice-" + UUID.randomUUID(),
                    contentType = "audio/aac",
                    fileName = "voice-note.aac",
                    bytes = bytes,
                    voiceNote = true,
                )
                stage = SignalVoiceStage.Review(clip, duration.coerceAtMost(SIGNAL_VOICE_LIMIT_MS.toLong()))
            } catch (_: Exception) {
                if (!isActive) return@launch
                cancel()
                if (allowed()) report("Recording interrupted or too short. Try again.")
            }
        }
    }

    fun stop(recording: SignalVoiceStage.Recording) {
        if (stage !== recording || !checkAccess()) return
        stage = SignalVoiceStage.Finishing
        finish?.complete(Unit)
    }

    fun togglePlayback(review: SignalVoiceStage.Review) {
        if (stage !== review || !checkAccess()) return
        operation?.cancel()
        if (review.playing) {
            stage = review.copy(playing = false)
            return
        }
        stage = review.copy(playing = true)
        operation = scope.launch {
            try {
                media.play(review.item.bytes, SIGNAL_VOICE_LIMIT_MS, allowed)
            } catch (_: Exception) {
                if (isActive && checkAccess()) {
                    cancel()
                    report("Could not play the voice message. Please record it again.")
                }
                return@launch
            }
            if (isActive && checkAccess()) stage = review
        }
    }

    fun attach(review: SignalVoiceStage.Review) {
        if (stage !== review || review.playing || !checkAccess()) return
        if (stageAttachment(review.item)) cancel()
    }
}

@Composable
internal fun SignalVoiceDialog(voice: SignalVoiceReview) {
    val stage = voice.stage ?: return
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(voice) {
        while (isActive && voice.checkAccess()) {
            now = SystemClock.elapsedRealtime()
            delay(250)
        }
    }
    AlertDialog(
        onDismissRequest = voice::cancel,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (stage is SignalVoiceStage.Review) "Review voice message" else "Record voice message") },
        text = {
            when (stage) {
                SignalVoiceStage.Starting -> Text("Starting microphone…")
                SignalVoiceStage.Finishing -> Text("Preparing preview…")
                is SignalVoiceStage.Recording -> {
                    val seconds = ((now - stage.startedAt) / 1_000).coerceIn(0, 90)
                    Text("Recording · " + seconds + " of 90 seconds")
                }
                is SignalVoiceStage.Review -> Column {
                    Text("Add a caption and tap Send after attaching.")
                    TextButton(onClick = { voice.togglePlayback(stage) }) {
                        val seconds = (stage.durationMs + 999) / 1_000
                        Text(if (stage.playing) "Stop preview" else "Play preview · " + seconds + " s")
                    }
                }
            }
        },
        confirmButton = {
            when (stage) {
                is SignalVoiceStage.Recording -> TextButton(onClick = { voice.stop(stage) }) { Text("Stop") }
                is SignalVoiceStage.Review -> TextButton(
                    enabled = !stage.playing,
                    onClick = { voice.attach(stage) },
                ) { Text("Attach") }
                else -> Unit
            }
        },
        dismissButton = { TextButton(onClick = voice::cancel) { Text("Discard") } },
    )
}

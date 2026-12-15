package ai.alphacompute.nativeapp.notes

// spec/app/notes/recording.md, "A native recording stays under its own notification when Notes leaves the foreground"
internal data class TakeRoom(
    val current: Boolean,
    val allowed: Boolean,
    val front: Boolean,
    val busy: Boolean,
) {
    val mayOpen get() = current && allowed && front && !busy
    fun mayContinue(service: Boolean, visibleNotice: Boolean) =
        current && allowed && (front || (service && visibleNotice))
}

/** One recorder and its exact store survive a window replacement. All commands run on the main thread. */
internal class NoteTake(
    val store: NotesStore,
    val recorder: NotesVoiceRecorder,
    private val visit: NotesEditorVisit,
    private val clip: String,
) {
    private var take: Any? = null
    private var generation = 0L
    private var retired = false
    val noticeMarker = java.util.UUID.randomUUID().toString()
    private val capability = java.util.UUID.randomUUID().toString()
    val receipt get() = "$capability-$generation"
    val active get() = store.uiState.value.voiceRecording?.takeIf { !retired && it.take === take }

    fun begin(room: TakeRoom, foregroundOnly: Boolean): Boolean {
        val found = store.recoverable(visit)
        val note = found?.noteId ?: store.uiState.value.recordingTarget(visit) ?: return false
        if (found != null && found.recoveredClip != clip) return false
        if (retired || take != null || !room.mayOpen || !recorder.start(clip, note, found?.elapsedMs ?: 0L)) return false
        store.beginVoiceRecording(note, foregroundOnly)
        if (found != null) store.updateVoiceRecordingMeter(found.elapsedMs, 0.08f)
        take = store.uiState.value.voiceRecording?.take
        return true
    }

    fun leave() {
        val shown = active ?: return
        if (shown.discardReview != null) store.reviewVoiceDiscard(shown, false)
    }

    fun update(room: TakeRoom, service: Boolean, visibleNotice: Boolean): Boolean {
        val shown = active ?: return false
        if (!room.mayContinue(service, visibleNotice)) return false
        if (!recorder.checkpoint(shown.noteId)) {
            finish(interrupted = true)
            store.offerInterrupted(recorder)
            return false
        }
        if (room.busy && !shown.paused) {
            pause(shown, true)
        } else if (shown.paused && shown.resumeBlocked != room.busy) {
            store.setRecordingPaused(shown, true, room.busy, recorder.elapsedMs())
            generation++
        }
        return active != null
    }

    private fun pause(shown: VoiceRecordingUiState, blocked: Boolean) {
        if (!recorder.changePause(true)) return finish()
        store.setRecordingPaused(shown, true, blocked, recorder.elapsedMs())
        generation++
    }

    fun control(action: RecordingAction, expected: String, room: TakeRoom) {
        val shown = active ?: return
        if (receipt != expected || !room.current || !room.allowed) return
        when (action) {
            RecordingAction.PAUSE -> if (!shown.paused) pause(shown, room.busy)
            RecordingAction.RESUME -> if (shown.paused && !shown.resumeBlocked && room.mayOpen) {
                if (!recorder.changePause(false)) return finish()
                store.setRecordingPaused(shown, false, false, recorder.elapsedMs())
                generation++
            }
            else -> return
        }
    }

    fun finish(discarded: Boolean = false, interrupted: Boolean = false) {
        if (retired) return
        val shown = active
        retired = true
        if (take == null) return
        if (discarded) return recorder.cancelAndDelete()
        if (interrupted) {
            recorder.interrupt()
            store.cancelVoiceRecording()
            return
        }
        val saved = recorder.stopAndSave()
        if (shown == null) return
        if (saved != null) {
            store.finishVoiceRecording(shown.noteId, saved.filePath, saved.durationMs, clip)
        } else {
            store.cancelVoiceRecording("Could not finish recording. Check the recording length and free storage.")
            store.offerInterrupted(recorder)
        }
    }
}

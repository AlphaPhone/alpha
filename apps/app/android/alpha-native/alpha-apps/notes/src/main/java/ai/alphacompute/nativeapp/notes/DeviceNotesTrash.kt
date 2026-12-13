package ai.alphacompute.nativeapp.notes

import java.time.Instant
import java.time.format.DateTimeFormatterBuilder

internal data class NotesTrashReview(
    val entries: List<TrashedNoteEntry>,
    val revision: Int?,
    val target: TrashedNoteEntry?,
) {
    fun matches(state: NotesUiState): Boolean =
        entries.isNotEmpty() && entries == state.trashedNotes && revision == state.displayedRevision &&
            (target == null || target in entries)
}

// spec/app/notes/trash.md, "A deleted note stays for three days"; spec/app/notes/trash.md, "Only the owner confirms, only what was shown, and only while storage works"
internal class DeviceNotesTrash(
    private val disk: NotesPersistence,
    private val clock: () -> Long,
    private val eraseClip: (String) -> Boolean,
) {
    private fun now(): Long {
        val last = disk.loadMeta("trash_time")?.toLongOrNull() ?: 0L
        val time = maxOf(last, clock(), disk.loadMeta("trash_move")?.toLongOrNull() ?: 0L)
        if (time > last) disk.putMeta("trash_time", time.toString())
        return time
    }

    private fun expired(entry: TrashedNoteEntry, now: Long) =
        now - Instant.parse(entry.deletedAtIso).toEpochMilli() >= RETENTION_MS

    fun move(note: NoteEntry): TrashedNoteEntry = disk.atomic {
        check(disk.findNote(note.id) == note)
        val time = maxOf(now(), (disk.loadMeta("trash_move")?.toLongOrNull() ?: 0L) + 1)
        val entry = TrashedNoteEntry(note, format.format(Instant.ofEpochMilli(time)))
        disk.putMeta("trash_move", time.toString())
        disk.putTrash(entry)
        disk.delete(note.id)
        entry
    }

    fun restore(entry: TrashedNoteEntry): NoteEntry? = disk.atomic {
        if (expired(entry, now()) || entry !in disk.loadTrash() || disk.findNote(entry.note.id) != null) {
            return@atomic null
        }
        val note = entry.note
        val restored = if (note.folderId != null && disk.loadFolders().none { it.id == note.folderId }) {
            note.copy(folderId = null)
        } else note
        disk.upsert(restored)
        check(disk.findNote(note.id) == restored)
        disk.dropTrash(entry)
        restored
    }

    fun read(review: NotesTrashReview? = null): List<TrashedNoteEntry> {
        val remaining = disk.atomic {
            val entries = disk.loadTrash()
            val time = if (entries.isEmpty()) 0L else now()
            if (review != null) check(review.entries == entries && (review.target == null || review.target in entries))
            val (removed, kept) = entries.partition { entry ->
                if (review == null) expired(entry, time) else review.target == null || entry == review.target
            }
            val clips = removed.flatMap { it.note.voiceClips }.map { it.filePath }
            if (clips.isNotEmpty()) disk.putMeta(CLEANUP, NotesJsonCodec.encodeStringSet(pending() + clips))
            removed.forEach(disk::dropTrash)
            kept
        }
        runCatching {
            if (pending().isNotEmpty()) disk.atomic {
                val live = (disk.loadAll() + disk.loadTrash().map { it.note })
                    .flatMap { it.voiceClips }.mapTo(HashSet()) { it.filePath }
                val left = pending().filterTo(mutableSetOf()) { it !in live && !eraseClip(it) }
                disk.putMeta(CLEANUP, NotesJsonCodec.encodeStringSet(left))
            }
        }
        return remaining
    }

    private fun pending() = NotesJsonCodec.decodeStringSet(disk.loadMeta(CLEANUP))

    companion object {
        private const val CLEANUP = "trash_clip_cleanup"
        private const val RETENTION_MS = 3L * 24 * 60 * 60 * 1_000
        private val format = DateTimeFormatterBuilder().appendInstant(3).toFormatter()
    }
}

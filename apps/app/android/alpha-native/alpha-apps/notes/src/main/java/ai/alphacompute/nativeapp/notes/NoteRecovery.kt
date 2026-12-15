package ai.alphacompute.nativeapp.notes

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.zip.CRC32

internal data class InterruptedTake(val clip: String, val note: String, val elapsed: Long, val damaged: Boolean)

// spec/app/notes/recording.md, "Story: Pick up a recording a crash cut off"
internal class NoteJournal(private val directory: File) {
    private val pending = File(directory, ".recording")
    private val retired = File(directory, ".retired")
    private val journal = File(pending, "journal")
    private val audio = File(pending, "audio.aac")
    private val source = File(pending, "current.aac")
    private var copied = 0L
    private val digest = CRC32()
    private data class Head(
        val clip: String, val note: String, val size: Long = 0, val frames: Long = 0, val handed: Boolean = false,
    ) {
        val elapsed get() = frames * FRAME_MS
    }

    private var head: Head? = null
    private fun saved(clip: String) = File(directory, "voice_$clip.aac")
    private fun move(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    private fun publish(next: Head) {
        val payload = ByteArrayOutputStream()
        DataOutputStream(payload).use {
            it.writeUTF("notes-adts-v1")
            it.writeUTF(directory.name)
            it.writeUTF(next.clip)
            it.writeUTF(next.note)
            it.writeLong(next.size)
            it.writeLong(next.frames)
            it.writeLong(digest.value)
            it.writeBoolean(next.handed)
        }
        val bytes = payload.toByteArray()
        val temp = File(pending, "writing")
        FileOutputStream(temp).use {
            it.write(bytes)
            DataOutputStream(it).writeLong(CRC32().apply { update(bytes) }.value)
            it.fd.sync()
        }
        move(temp, journal)
        head = next
    }

    private fun clean() {
        if (!retired.exists()) return
        for (name in listOf("journal", "writing", "audio.aac", "current.aac")) {
            Files.deleteIfExists(File(retired, name).toPath())
        }
        Files.delete(retired.toPath())
    }

    fun retire(): Boolean = runCatching {
        clean()
        if (pending.exists()) move(pending, retired)
        head = null
        runCatching { clean() }
        true
    }.getOrDefault(false)

    fun stored(clip: VoiceNoteClip): Boolean {
        val current = head ?: return false
        return current.handed && current.clip == clip.id && saved(current.clip).absolutePath == clip.filePath && retire()
    }

    fun recover(known: List<VoiceNoteClip>): InterruptedTake? {
        head = null
        runCatching { clean() }
        if (!pending.exists()) return null
        return try {
            check(journal.length() in 9L..100_000L)
            val bytes = journal.readBytes()
            val checksum = CRC32().apply { update(bytes, 0, bytes.size - 8) }
            val input = DataInputStream(bytes.inputStream())
            check(input.readUTF() == "notes-adts-v1" && input.readUTF() == directory.name)
            val id = input.readUTF()
            val note = input.readUTF()
            val size = input.readLong()
            val frames = input.readLong()
            val expected = input.readLong()
            val handed = input.readBoolean()
            check(input.readLong() == checksum.value && input.available() == 0)
            check(id.matches(CLIP) && note.isNotBlank() && size >= 0 && frames in 0L..size / 7)
            val terminal = saved(id)
            if (known.any { it.id == id || it.filePath == terminal.absolutePath }) {
                check(handed && known.any { it.id == id && it.filePath == terminal.absolutePath })
                retire()
                return null
            }
            if (size == 0L) {
                check(frames == 0L && expected == 0L && !handed)
                retire()
                return null
            }
            if (handed && !audio.exists() && terminal.isFile) move(terminal, audio)
            check(!terminal.exists() && audio.isFile && audio.length() >= size && frames > 0)
            digest.reset()
            RandomAccessFile(audio, "rw").use { file ->
                val chunk = ByteArray(64 * 1024)
                while (file.filePointer < size) {
                    val length = minOf(chunk.size.toLong(), size - file.filePointer).toInt()
                    file.readFully(chunk, 0, length)
                    digest.update(chunk, 0, length)
                }
                check(digest.value == expected)
                if (file.length() > size) file.setLength(size)
            }
            head = Head(id, note, size, frames)
            if (handed) publish(checkNotNull(head))
            Files.deleteIfExists(source.toPath())
            InterruptedTake(id, note, frames * FRAME_MS, false)
        } catch (_: Exception) {
            InterruptedTake("", "", 0, true)
        }
    }

    fun begin(clip: String, note: String, resume: Boolean): File {
        require(clip.matches(CLIP) && note.isNotBlank())
        if (resume) {
            val current = checkNotNull(head)
            check(current.clip == clip && !current.handed && current.size > 0L)
            publish(current.copy(note = note))
            Files.deleteIfExists(source.toPath())
        } else {
            clean()
            check(!saved(clip).exists() && pending.mkdir())
            try {
                digest.reset()
                publish(Head(clip, note))
            } catch (failure: Exception) {
                retire()
                throw failure
            }
        }
        copied = 0L
        check(source.createNewFile())
        return source
    }

    fun bind(note: String) {
        val current = checkNotNull(head)
        if (current.note != note) publish(current.copy(note = note))
    }

    fun checkpoint(terminal: Boolean): Boolean {
        val start = copied
        RandomAccessFile(source, "r").use { input ->
            val end = input.length()
            val buffer = ByteArray(384 * 1024)
            while (copied < end) {
                val size = minOf(buffer.size.toLong(), end - copied).toInt()
                input.seek(copied)
                input.readFully(buffer, 0, size)
                var limit = 0
                var frames = 0
                while (limit + 7 <= size && (frames + 1) * FRAME_MS <= 27_000) {
                    fun byte(offset: Int) = buffer[limit + offset].toInt() and 255
                    check(byte(0) == 255 && byte(1) and 246 == 240)
                    check(byte(2) and 252 == 96 && byte(2) and 1 == 0 && byte(3) shr 6 == 1 && byte(6) and 3 == 0)
                    val frameSize = ((byte(3) and 3) shl 11) + (byte(4) shl 3) + (byte(5) shr 5)
                    check(frameSize > 7)
                    if (limit + frameSize > size) break
                    limit += frameSize
                    frames++
                }
                if (limit == 0) {
                    check(!terminal)
                    break
                }
                val active = checkNotNull(head)
                RandomAccessFile(audio, "rw").use {
                    check(it.length() == active.size)
                    it.seek(active.size)
                    it.write(buffer, 0, limit)
                    it.fd.sync()
                }
                digest.update(buffer, 0, limit)
                publish(active.copy(size = active.size + limit, frames = active.frames + frames))
                copied += limit
            }
        }
        return copied > start
    }

    fun submit(): RecordedVoiceFile? {
        val active = head ?: return null
        if (active.size == 0L || active.handed || audio.length() != active.size || saved(active.clip).exists()) return null
        publish(active.copy(handed = true))
        val target = saved(active.clip)
        try {
            move(audio, target)
        } catch (failure: Exception) {
            head = active
            throw failure
        }
        return RecordedVoiceFile(target.absolutePath, active.elapsed)
    }

    companion object {
        private val CLIP = Regex("[A-Za-z0-9_-]{1,128}")
        private const val FRAME_MS = 64L // AAC-LC, 1,024 samples at 16 kHz
    }
}

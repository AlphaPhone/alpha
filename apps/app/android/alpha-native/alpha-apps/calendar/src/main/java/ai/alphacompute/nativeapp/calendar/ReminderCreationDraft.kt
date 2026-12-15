// spec/app/calendar/editor.md, "A private quick reminder is sent once, then checked by its own identity"
package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.CalendarCreateRequest
import ai.alphacompute.nativeapp.common.ipc.CalendarCreation
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class KeptCreation(
    val form: CalendarCreation, val pending: Boolean = false, val version: UUID = UUID.randomUUID(),
) {
    fun encode() = "$version|$pending|${form.encoded}".toByteArray()
    companion object {
        fun decode(bytes: ByteArray): KeptCreation {
            val parts = bytes.toString(Charsets.UTF_8).split('|', limit = 3)
            val held = KeptCreation(CalendarCreation.decode(parts[2]), parts[1].toBooleanStrict(), UUID.fromString(parts[0]))
            require(held.encode().contentEquals(bytes))
            return held
        }
    }
}

internal interface CreationSlot {
    suspend fun read(): KeptCreation?
    suspend fun replace(expected: KeptCreation?, next: KeptCreation?)
}

internal class ReminderComposer(
    private val slot: CreationSlot, private val session: ResidentSession, day: LocalDate, initial: KeptCreation?,
    val zone: ZoneId,
) {
    private val serial = Mutex()
    private var saved by mutableStateOf(initial)
    var draft by mutableStateOf(initial ?: KeptCreation(CalendarCreation(day.toString())))
        private set
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    val kept get() = draft === saved
    val edited get() = saved != null || failed || writing
    var writing by mutableStateOf(false)
        private set

    fun edit(scope: CoroutineScope, next: CalendarCreation) {
        if (busy || draft.pending || next.key != draft.form.key || runCatching { next.encoded }.isFailure) return
        val update = KeptCreation(next)
        draft = update
        writing = true
        failed = false
        // Queue at the tap. Only the latest unsaved version needs a disk write.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                serial.withLock {
                    if (draft !== update) return@withLock
                    try {
                        slot.replace(saved, update)
                        saved = update
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        if (draft === update) writing = false
                    }
                }
            }
        }
    }

    suspend fun discard(confirmed: KeptCreation, current: () -> Boolean): Boolean {
        if (busy || writing || draft !== confirmed || !current()) return false
        busy = true
        return try {
            slot.replace(saved, null)
            current()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
            false
        } finally {
            busy = false
        }
    }

    suspend fun submit(
        reviewed: KeptCreation, now: Long, elapsed: Long, current: () -> Boolean,
        send: suspend (CalendarCreateRequest) -> String?,
    ): Boolean {
        if (busy || writing || !kept || reviewed !== draft || !current()) return false
        val request = CalendarCreateRequest.create(session, reviewed.form, reviewed.pending, now, elapsed, zone) ?: return false
        busy = true
        return try {
            if (reviewed.pending) {
                if (slot.read() != reviewed) return false
            } else {
                val pending = KeptCreation(reviewed.form, pending = true)
                slot.replace(reviewed, pending)
                saved = pending
                draft = pending
            }
            if (!current() || send(request) != request.receipt || !current()) return false
            slot.replace(saved, null)
            current()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
            false
        } finally {
            busy = false
        }
    }
}

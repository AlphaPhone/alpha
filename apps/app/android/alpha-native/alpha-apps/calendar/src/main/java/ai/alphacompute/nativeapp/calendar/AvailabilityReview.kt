package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.ipc.AlphaCalendarAvailability
import ai.eliza.plugins.calendar.read.SelectedCalendarReader.AVAILABILITY_SELECTED
import android.Manifest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.runInterruptible

// spec/app/calendar/sharing.md, "Story: Choose the calendars and see the answer before it is shared"
internal sealed interface AvailabilityStep {
    data object Waiting : AvailabilityStep
    data object NeedsAccess : AvailabilityStep
    data object Loading : AvailabilityStep
    class Choosing(val offered: List<AvailabilityChoice>, val ticked: Set<Long> = emptySet()) : AvailabilityStep {
        val canCheck get() = ticked.size in 1..AVAILABILITY_SELECTED
        fun enabled(id: Long) = id in ticked || ticked.size < AVAILABILITY_SELECTED
    }
    class Reading(val chosen: List<AvailabilityChoice>) : AvailabilityStep
    class Answered(val summary: String) : AvailabilityStep
    data object Sharing : AvailabilityStep
    class Unavailable(val message: String) : AvailabilityStep
    data object Closed : AvailabilityStep
}

internal class AvailabilityReview(
    val window: AlphaCalendarAvailability,
    val source: AvailabilityReader,
    val current: () -> Boolean,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val requestRead: ((String) -> Unit)? = null,
) {
    val range = availabilityRange(window)
    private val step = MutableStateFlow<AvailabilityStep>(AvailabilityStep.Waiting)
    val state = step.asStateFlow()
    private var focused: (() -> Boolean)? = null
    private var started = false

    private fun live() = step.value !== AvailabilityStep.Closed && focused?.invoke() == true && current()

    private fun move(shown: AvailabilityStep, next: AvailabilityStep) {
        if (step.value !== shown) return
        if (live()) step.compareAndSet(shown, next) else cancel()
    }

    fun open(dialogFocused: () -> Boolean) {
        if (step.value !== AvailabilityStep.Waiting) return
        focused = dialogFocused
        move(AvailabilityStep.Waiting, if (requestRead == null) AvailabilityStep.Loading else AvailabilityStep.NeedsAccess)
    }

    fun requestAccess() {
        val launch = requestRead ?: return
        if (step.value !== AvailabilityStep.NeedsAccess) return
        if (!live()) return cancel()
        if (close()) launch(Manifest.permission.READ_CALENDAR)
    }

    fun toggle(shown: AvailabilityStep.Choosing, choice: AvailabilityChoice) {
        if (shown.offered.none { it === choice } || !shown.enabled(choice.id)) return
        val ticked = if (choice.id in shown.ticked) shown.ticked - choice.id else shown.ticked + choice.id
        move(shown, AvailabilityStep.Choosing(shown.offered, ticked))
    }

    fun check(shown: AvailabilityStep.Choosing) {
        if (!shown.canCheck) return
        move(shown, AvailabilityStep.Reading(shown.offered.filter { it.id in shown.ticked }))
    }

    fun share(shown: AvailabilityStep.Answered) = move(shown, AvailabilityStep.Sharing)

    fun cancel() {
        close()
    }

    private fun close(): Boolean {
        if (step.getAndUpdate { AvailabilityStep.Closed } === AvailabilityStep.Closed) return false
        focused = null
        runCatching { source.retire() }
        return true
    }

    private suspend fun <T> read(block: () -> T?): T? {
        if (!live()) return null
        return runInterruptible(io) {
            try {
                if (step.value === AvailabilityStep.Closed) null else block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }

    private suspend fun unavailable(shown: AvailabilityStep, message: String): String? {
        move(shown, AvailabilityStep.Unavailable(message))
        step.first { it === AvailabilityStep.Closed }
        return null
    }

    suspend fun awaitAnswer(): String? {
        if (started) return null
        started = true
        try {
            val ready = step.first { it !== AvailabilityStep.Waiting && it !== AvailabilityStep.NeedsAccess }
            if (ready !== AvailabilityStep.Loading) return null
            val offered = read { source.calendars()?.toList() }
            if (offered.isNullOrEmpty() || offered.distinctBy { it.id }.size != offered.size) {
                return unavailable(AvailabilityStep.Loading, "No calendars could be verified.")
            }
            move(AvailabilityStep.Loading, AvailabilityStep.Choosing(offered))
            val reading = step.first { it !is AvailabilityStep.Choosing } as? AvailabilityStep.Reading ?: return null
            val chosen = reading.chosen
            if (chosen.any { !it.local }) {
                return unavailable(reading, "Availability is unknown. Synced calendars may be out of date.")
            }
            val preview = read { source.read(window, chosen) }
            val result = preview?.result
            if (preview == null || result == null || preview.summary.isBlank() ||
                window.checkedAnswer(result)?.optInt("calendarCount") != chosen.size
            ) return unavailable(reading, "Availability could not be verified.")
            move(reading, AvailabilityStep.Answered(preview.summary))
            if (step.first { it !is AvailabilityStep.Answered } !== AvailabilityStep.Sharing) return null
            val fresh = read { source.read(window, chosen) }
            if (fresh != preview) {
                return unavailable(AvailabilityStep.Sharing, "Availability changed or could not be verified.")
            }
            return result.takeIf { live() && close() }
        } finally {
            cancel()
        }
    }
}

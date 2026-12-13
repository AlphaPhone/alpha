package ai.alphacompute.nativeapp.clock

import ai.alphacompute.nativeapp.common.ipc.AlertAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClockAlarmPlaybackCoordinatorTest {

    private class RecordingRingerBackend : ClockRingerBackend {
        val startedSoundUris = mutableListOf<String?>()
        var stopSoundCount = 0
        var startVibrationCount = 0
        var stopVibrationCount = 0

        override fun startSound(ringtoneUri: String?) {
            startedSoundUris.add(ringtoneUri)
        }

        override fun stopSound() {
            stopSoundCount += 1
        }

        override fun startVibration(pattern: LongArray, repeatIndex: Int, usage: ClockVibrationUsage) {
            startVibrationCount += 1
        }

        override fun stopVibration() {
            stopVibrationCount += 1
        }
    }

    @Test
    fun foregroundServicePromotionStartsRingerOnceAndStopsOnlyItsOwnAlert() {
        val backend = RecordingRingerBackend()
        val ringer = ClockRingerController(backend)
        val coordinator = ClockAlarmPlaybackCoordinator(ringer)
        val request = ClockAlarmAudioRequest(
            id = "alarm-1",
            kind = RingingAlert.Kind.ALARM,
            title = "Wake up",
            subtitle = "07:00",
            ringtoneUri = "content://media/internal/audio/media/9",
            vibrate = true,
        )

        try {
            assertTrue(coordinator.onForegroundServicePromoted(request))
            assertEquals(listOf("content://media/internal/audio/media/9"), backend.startedSoundUris)
            assertEquals(1, backend.startVibrationCount)

            assertFalse(coordinator.onForegroundServicePromoted(request))
            assertEquals(1, backend.startedSoundUris.size)

            coordinator.stopAlert("other-alarm")
            assertEquals("alarm-1", ringer.currentAlertId)

            coordinator.stopAlert("alarm-1")
            assertNull(ringer.currentAlertId)
        } finally {
            ringer.release()
        }
    }

    // spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"
    @Test
    fun mutingStopsTheSameOccurrenceAcrossFallbackAndServiceIncludingLatePromotion() {
        val activityAudio = RecordingRingerBackend()
        val serviceAudio = RecordingRingerBackend()
        val activity = ClockRingerController(activityAudio)
        val service = ClockRingerController(serviceAudio)
        val coordinator = ClockAlarmPlaybackCoordinator(service)
        val request = ClockAlarmAudioRequest(
            AlertAddress("a".repeat(64), "wake").wireId, RingingAlert.Kind.ALARM,
            "Wake", "07:00", "content://media/internal/audio/media/9", vibrate = true, occurrenceMs = 1_000L,
        )
        try {
            assertTrue(activity.syncRinging(request.toRingingAlert()))
            ClockRingerController.mute(request.identity)
            assertNull(activity.currentAlertId)
            assertEquals(1, activityAudio.stopSoundCount)
            assertEquals(1, activityAudio.stopVibrationCount)
            assertFalse(coordinator.onForegroundServicePromoted(request))
            assertFalse(activity.syncRinging(request.toRingingAlert()))
            assertTrue(serviceAudio.startedSoundUris.isEmpty())

            val next = request.copy(occurrenceMs = 2_000L)
            assertTrue(coordinator.onForegroundServicePromoted(next))
            assertNull(ClockRingerController.mutedAlert.value)
            ClockRingerController.mute(request.identity)
            assertEquals(next.id, service.currentAlertId)
            assertTrue(service.isVibrating)
            ClockRingerController.mute(next.identity)
            assertNull(service.currentAlertId)
            assertEquals(1, serviceAudio.stopSoundCount)
            assertEquals(1, serviceAudio.stopVibrationCount)
            assertFalse(coordinator.onForegroundServicePromoted(next))

            val timer = next.copy(kind = RingingAlert.Kind.TIMER)
            assertTrue(coordinator.onForegroundServicePromoted(timer))
            ClockRingerController.mute(timer.identity)
            assertFalse(coordinator.onForegroundServicePromoted(timer))
            val other = timer.copy(id = AlertAddress("b".repeat(64), "wake").wireId)
            assertTrue(coordinator.onForegroundServicePromoted(other))
            assertEquals(listOf(next.ringtoneUri, timer.ringtoneUri, other.ringtoneUri), serviceAudio.startedSoundUris)
        } finally {
            activity.release()
            service.release()
            ClockRingerController.stopAlertInProcess(request.id)
        }
    }
}

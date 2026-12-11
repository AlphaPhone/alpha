package ai.alphacompute.nativeapp.clock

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
    fun foregroundServicePromotionStartsRingerOnceAndBlocksDuplicateActivityStart() {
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
            assertFalse(coordinator.canPlayAudio(activityVisible = false))
            assertTrue(coordinator.onForegroundServicePromoted(request))
            assertTrue(coordinator.isForegroundServiceRinging("alarm-1"))
            assertTrue(coordinator.canPlayAudio(activityVisible = false))
            assertEquals(listOf("content://media/internal/audio/media/9"), backend.startedSoundUris)
            assertEquals(1, backend.startVibrationCount)

            assertFalse(coordinator.onForegroundServicePromoted(request))
            assertEquals(1, backend.startedSoundUris.size)

            assertFalse(coordinator.syncFromActivity(request.toRingingAlert(), activityVisible = true))
            assertEquals(1, backend.startedSoundUris.size)

            coordinator.stopAlert("other-alarm")
            assertTrue(coordinator.isForegroundServiceRinging("alarm-1"))
            assertEquals("alarm-1", ringer.currentAlertId)

            coordinator.stopAlert("alarm-1")
            assertFalse(coordinator.isForegroundServiceRinging("alarm-1"))
            assertNull(ringer.currentAlertId)
        } finally {
            ringer.release()
        }
    }

    @Test
    fun unguardedBackgroundActivitySyncRefusesAudioAndPromotionFailureFailsClosed() {
        val backend = RecordingRingerBackend()
        val ringer = ClockRingerController(backend)
        val coordinator = ClockAlarmPlaybackCoordinator(ringer)
        val alert = RingingAlert(
            id = "timer-1",
            kind = RingingAlert.Kind.TIMER,
            title = "Tea",
            subtitle = "05:00",
            ringtoneUri = null,
            vibrate = true,
        )

        try {
            assertFalse(coordinator.syncFromActivity(alert, activityVisible = false))
            assertTrue(backend.startedSoundUris.isEmpty())
            assertNull(ringer.currentAlertId)

            assertTrue(coordinator.syncFromActivity(alert, activityVisible = true))
            assertEquals("timer-1", ringer.currentAlertId)
            assertEquals(1, backend.startedSoundUris.size)

            assertFalse(coordinator.syncFromActivity(alert, activityVisible = false))
            assertNull(ringer.currentAlertId)

            val request = ClockAlarmAudioRequest(
                id = "timer-1",
                kind = RingingAlert.Kind.TIMER,
                title = "Tea",
                subtitle = "05:00",
                ringtoneUri = null,
                vibrate = false,
            )
            assertTrue(coordinator.onForegroundServicePromoted(request))
            assertTrue(coordinator.isForegroundServiceRinging("timer-1"))

            coordinator.onForegroundServicePromotionFailed("timer-1")
            assertFalse(coordinator.isForegroundServiceRinging("timer-1"))
            assertNull(ringer.currentAlertId)
        } finally {
            ringer.release()
        }
    }
}

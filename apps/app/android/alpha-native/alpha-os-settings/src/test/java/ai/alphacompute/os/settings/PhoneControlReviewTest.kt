package ai.alphacompute.os.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneControlReviewTest {
    private val review = PhoneControlReview()
    private val offer = PhoneControlReview.Offer("ticket", notes = true, system = false)

    @Test fun onlyTheReviewedScopeCanBeClaimedOnceAfterTheOwnerConfirms() {
        val visit = review.start { true }
        review.show(visit, offer)
        assertNull(review.confirm(offer))
        review.open(offer)
        assertFalse(review.claim(visit, true, false))
        assertSame(visit, review.confirm(offer))
        assertNull(review.confirm(offer))
        assertFalse(review.claim(visit, true, true))
        assertTrue(review.claim(visit, true, false))
        assertFalse(review.claim(visit, true, false))
        assertTrue(review.finish(visit, true) == true)
        assertNull(review.finish(visit, true))
        assertFalse(review.active)
        assertNull(review.offer)
    }

    // spec/app/assistant/context.md, "Story: Be offered only what this phone can do"
    @Test fun cancelAndReentryInvalidateDelayedOffersClaimsAndResults() {
        val first = review.start { true }
        review.cancel()
        review.show(first, offer)
        assertNull(review.offer)
        val second = review.start { true }
        review.show(second, offer)
        review.open(offer)
        review.confirm(offer)
        var visible = true
        val latest = review.start { visible }
        review.show(latest, offer.copy())
        review.open(offer)
        assertFalse(review.active)
        assertFalse(review.claim(second, true, false))
        assertNull(review.finish(second, true))
        assertFalse(review.onOwnerScreen(second))
        assertTrue(review.onOwnerScreen(latest))
        val latestOffer = requireNotNull(review.offer)
        review.open(latestOffer)
        assertSame(latest, review.confirm(latestOffer))
        assertTrue(review.claim(latest, true, false))
        visible = false
        assertNull(review.finish(latest, true))
        visible = true
        assertFalse(review.onOwnerScreen(latest))
        assertNull(review.offer)
    }

    @Test fun bothTheLiveClaimAndReadbackAreRequiredForSuccess() {
        for (verified in listOf(false, true)) {
            val visit = review.start { true }
            review.show(visit, offer.copy(notes = false))
            assertNull(review.offer)
            review.show(visit, offer)
            review.open(offer)
            review.confirm(offer)
            if (!verified) assertTrue(review.claim(visit, true, false))
            assertTrue(review.finish(visit, verified) == false)
        }
    }

    @Test fun deviceBusyConflictRaisesBusyNoticeAndBlocksReopenUntilDismissedOrCancelled() {
        val visit = review.start { true }
        review.show(visit, offer)
        review.open(offer)
        assertSame(visit, review.confirm(offer))
        assertTrue(review.claim(visit, true, false))
        assertTrue(review.finish(visit, false, PhoneControlReview.ERROR_DEVICE_BUSY) == false)
        assertTrue(review.busyNotice)
        assertFalse(review.active)
        assertNull(review.offer)

        val next = review.start { true }
        review.show(next, offer)
        review.open(offer)
        assertFalse(review.active)

        review.dismissBusyNotice()
        assertFalse(review.busyNotice)
        review.open(offer)
        assertTrue(review.active)

        review.cancel()
        assertFalse(review.busyNotice)
        assertFalse(review.active)
    }

    @Test fun registrationChangedConflictDoesNotRaiseBusyNotice() {
        val visit = review.start { true }
        review.show(visit, offer)
        review.open(offer)
        assertSame(visit, review.confirm(offer))
        assertTrue(review.claim(visit, true, false))
        assertTrue(review.finish(visit, false, PhoneControlReview.ERROR_REGISTRATION_CHANGED) == false)
        assertFalse(review.busyNotice)
    }
}

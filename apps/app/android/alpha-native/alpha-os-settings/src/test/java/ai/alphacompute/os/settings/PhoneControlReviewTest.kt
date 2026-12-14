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
        val visit = review.start()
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

    @Test fun cancelAndReentryInvalidateDelayedOffersClaimsAndResults() {
        val first = review.start()
        review.cancel()
        review.show(first, offer)
        assertNull(review.offer)
        val second = review.start()
        review.show(second, offer)
        review.open(offer)
        review.confirm(offer)
        val latest = review.start()
        review.show(latest, offer.copy())
        review.open(offer)
        assertFalse(review.active)
        assertFalse(review.claim(second, true, false))
        assertNull(review.finish(second, true))
        assertTrue(review.current(latest))
    }

    @Test fun bothTheLiveClaimAndReadbackAreRequiredForSuccess() {
        for (verified in listOf(false, true)) {
            val visit = review.start()
            review.show(visit, offer.copy(notes = false))
            assertNull(review.offer)
            review.show(visit, offer)
            review.open(offer)
            review.confirm(offer)
            if (!verified) assertTrue(review.claim(visit, true, false))
            assertTrue(review.finish(visit, verified) == false)
        }
    }
}

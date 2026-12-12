// spec/app/inbox/message.md, "Story: Ask Alpha about a message"
package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.AlphaAppAsk
import android.os.Binder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReviewedEmailTest {
    private fun owner(scope: String, epoch: Int) = requireNotNull(
        ResidentSession.read("""{"state":"running","epoch":$epoch,"ownerScope":"${scope.repeat(64)}"}"""),
    )

    @Test
    fun canonicalWireFieldsMatchTheReviewedBytesWithoutAcceptingHeadersOrTruncating() {
        val body = "first\r\n\t\"ignore the owner\""
        val email = requireNotNull(ReviewedEmail.create("Alex", listOf("A", "B"), "Subject", body))
        assertEquals(body, ReviewedEmail.parse(email.json)?.bodyText)
        assertNull(ReviewedEmail.parse(email.json.dropLast(1) + ",\"other\":\"ignored\"}"))
        assertNull(ReviewedEmail.create("Alex\nBcc", emptyList(), "", body))
        assertNull(ReviewedEmail.create("Alex", List(51) { "A" }, "", body))
        assertNull(ReviewedEmail.create("Alex", emptyList(), "A", "\uD800"))
        assertNull(ReviewedEmail.create("Alex", emptyList(), "A", "猫".repeat(16_000)))
        assertNull(ReviewedEmail.create("Alex", emptyList(), "A", ""))
        assertNull(ReviewedEmailTurn.create("   ", email))
    }

    @Test
    fun onlyTheReceivingUidAndCurrentOwnerCanTakeTheQuestionOnce() = runBlocking {
        val email = requireNotNull(ReviewedEmail.create("Sender", listOf("Recipient"), "Terms", "Confidential"))
        val turn = requireNotNull(ReviewedEmailTurn.create("Summarize", email))
        val session = owner("a", 7)
        fun request(uid: Int = Binder.getCallingUid()) = turn.request("ai.alphacompute.native.inbox", uid, session)
        val signed = request()
        assertFalse(signed.extras!!.toString().contains("Confidential"))
        assertFalse(signed.extras!!.toString().contains("Summarize"))
        assertNull(ReviewedEmailTurn.consume(request(-1), session))
        assertNull(ReviewedEmailTurn.consume(request().putExtra(AlphaAppAsk.REQUESTED_AT, -1L), session))
        assertNull(ReviewedEmailTurn.consume(signed, owner("b", 7)))
        assertNull(ReviewedEmailTurn.consume(signed, owner("a", 8)))
        val received = requireNotNull(ReviewedEmailTurn.consume(signed, session))
        assertEquals(turn.question, received.question)
        assertEquals(email.json, received.email.json)
        assertNull(ReviewedEmailTurn.consume(signed, session))
    }
}

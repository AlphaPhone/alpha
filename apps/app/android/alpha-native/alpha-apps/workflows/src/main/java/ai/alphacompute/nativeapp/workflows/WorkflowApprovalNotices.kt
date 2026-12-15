// spec/app/workflows/approvals.md, "A tap reads the approval it names again from the agent, whatever the phone believed"
package ai.alphacompute.nativeapp.workflows

import ai.alphacompute.nativeapp.common.ipc.WorkflowNoticeChannel
import android.content.Intent
import org.json.JSONObject

private fun PendingApprovalItem.noticeIdentity() = JSONObject()
    .put("workflowId", workflowId).put("versionId", workflowVersionId).put("runId", runId)
    .put("nodeId", nodeId).put("iteration", iteration).put("expiresAt", expiresAtMs)

internal class WorkflowApprovalNotices {
    private val offered = mutableMapOf<String, String>()

    suspend fun sync(channel: WorkflowNoticeChannel, store: WorkflowsStore, shown: WorkflowsUiState, active: () -> Boolean) {
        val waiting = shown.approvals.filter { it.source == ApprovalSource.WORKFLOW_EXECUTION }
        if (!shown.incomplete) {
            val remaining = waiting.mapTo(mutableSetOf()) { it.id }
            for ((key, operation) in offered.toMap()) {
                if (key in remaining) continue
                channel.request("withdrawNativeApproval", JSONObject().put("id", operation), active) ?: return
                offered.remove(key)
            }
        }
        for (item in waiting) {
            if (item.id in offered || !store.canOfferApproval(item, active)) continue
            val post = channel.request("offerNativeApproval", item.noticeIdentity()) {
                active() && item.waiting(System.currentTimeMillis())
            } ?: return
            if (post.optString("status") in setOf("succeeded", "posted", "unknown")) {
                val id = post.optString("id")
                if (id.isNotEmpty()) offered[item.id] = id
            }
        }
    }

    fun needsSync(shown: WorkflowsUiState): Boolean = offered.isNotEmpty() ||
        shown.approvals.any { it.source == ApprovalSource.WORKFLOW_EXECUTION }

    suspend fun open(channel: WorkflowNoticeChannel, store: WorkflowsStore, launch: Intent, active: () -> Boolean): Boolean {
        val input = JSONObject().put("action", launch.action).put("data", launch.dataString)
        val result = channel.request("pendingNativeApproval", input, active) ?: return false
        val token = result.optString("token")
        if (token.isEmpty()) {
            store.noticeUnavailable(true)
            return true
        }
        val tap = ApprovalTap(token, result.optString("runId"), result.optString("workflowId"), result.optString("versionId"))
        return when (store.openApprovalNotice(tap, active) { row ->
            channel.request("matchNativeApproval", row.noticeIdentity().put("token", token), active)
                ?.opt("matches") as? Boolean
        }) {
            TapOpening.OPENED -> true
            TapOpening.DEFERRED -> false
            TapOpening.GONE -> {
                val gone = JSONObject().put("token", token).put("unavailable", true)
                channel.request("consumeNativeApproval", gone, active) ?: return false
                store.noticeUnavailable(true)
                true
            }
        }
    }

    suspend fun seen(channel: WorkflowNoticeChannel, review: ApprovalReview) {
        val token = review.noticeToken ?: return
        channel.request("consumeNativeApproval", review.item.noticeIdentity().put("token", token)) {
            review.item.waiting(System.currentTimeMillis())
        }
    }
}

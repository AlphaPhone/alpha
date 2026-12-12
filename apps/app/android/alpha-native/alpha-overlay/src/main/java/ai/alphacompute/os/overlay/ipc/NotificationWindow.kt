package ai.alphacompute.os.overlay.ipc

import ai.alphacompute.nativeapp.common.ipc.NotificationDigestPolicy
import org.json.JSONArray
import org.json.JSONObject

internal class NotificationWindow {
    private var epoch: String? = null
    private var through = 0L
    private var after = 0L
    private var complete = false
    private var skipped = false
    private var pageCount = 0
    private val entries = JSONArray()

    val needsPage get() = !complete && pageCount < MAX_PAGES
    val partial get() = !complete || skipped || entries.length() > AlphaOverlayBrokerProtocol.MAX_DIGEST_ENTRIES

    fun request(callId: String, limit: Int): AlphaOverlayBrokerProtocol.BrokerRequestFrame {
        val opening = AlphaOverlayBrokerProtocol.buildNotificationsFeedRequest(callId, limit)
        val pinned = epoch ?: return opening
        return opening.copy(path = "/api/notifications?nativeTransport=true&afterSequence=$after" +
            "&nativeEpoch=$pinned&throughSequence=$through&limit=128")
    }

    fun append(raw: String): Boolean = runCatching {
        check(needsPage)
        val page = JSONObject(raw)
        require(page.opt("serviceStatus") == "ready")
        val from = page.opt("nativeEpoch") as? String ?: return false
        require(EPOCH.matches(from) && (epoch == null || epoch == from))
        val end = page.sequence("throughSequence")
        require(epoch == null || through == end)
        val next = page.sequence("nextSequence")
        val done = page.opt("complete") as? Boolean ?: return false
        require(if (done) next == end && end >= after else next > after && next < end)
        val items = page.getJSONArray("notifications")
        require(items.length() <= 128)
        val floor = if (epoch == null && !done) (end - AlphaOverlayBrokerProtocol.MAX_DIGEST_ENTRIES).coerceAtLeast(0) else 0L
        var previous = after
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val sequence = item.sequence("nativeSequence")
            require(item.opt("nativeEpoch") == from && sequence > previous && sequence <= next)
            previous = sequence
            if (sequence > floor) entries.put(item)
        }
        require(done || previous == next)
        skipped = skipped || floor > 0
        epoch = from
        through = end
        after = maxOf(next, floor)
        complete = done
        pageCount++
        true
    }.getOrDefault(false)

    fun digest(locked: Boolean, unlocked: Boolean, policy: (List<String>) -> BooleanArray?) =
        AlphaOverlayBrokerProtocol.parseNotificationRows(entries, System.currentTimeMillis(), locked, unlocked) { packages ->
            if (!NotificationDigestPolicy.valid(packages)) return@parseNotificationRows null
            val allowed = policy(packages) ?: return@parseNotificationRows null
            if (allowed.size != packages.size) return@parseNotificationRows null
            packages.filterIndexed { index, _ -> !allowed[index] }.toSet()
        }

    private fun JSONObject.sequence(key: String): Long = when (val value = get(key)) {
        is Int -> value.toLong()
        is Long -> value
        else -> error("Invalid notice sequence")
    }.also { require(it in 0L..9_007_199_254_740_991L) }

    private companion object {
        const val MAX_PAGES = 6
        val EPOCH = Regex("[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}")
    }
}

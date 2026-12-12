package ai.alphacompute.nativeapp.messages

internal const val MESSAGE_PAGE_SIZE = 200

data class MessagePage(
    val threads: List<MessageThread>,
    val more: Boolean = false,
    val earlier: Boolean = false,
    val unreadTotal: Int? = null,
)

internal val RawSmsRow.notice: MessageNotice?
    get() {
        if (type != SmsProviderMappers.MESSAGE_TYPE_INBOX || dateEpochMs <= 0) return null
        val row = media?.rowId ?: id.toLongOrNull() ?: return null
        if (row <= 0 || media != null && dateEpochMs % 1000L != 0L) return null
        return MessageNotice(media != null, row, dateEpochMs)
    }

internal data class MessageQuery(
    val mms: Boolean,
    val limit: Int,
    val thread: Long? = null,
    val target: MessageNotice? = null,
) {
    val clause get() = when {
        target != null -> " AND _id=? AND date=?"
        thread != null -> " AND thread_id=?"
        else -> ""
    }
    val args get() = when {
        target != null -> arrayOf(target.row.toString(), target.providerDate.toString())
        thread != null -> arrayOf(thread.toString())
        else -> emptyArray<String>()
    }
}

private val MessageNotice.providerDate get() = if (mms) atMs / 1000 else atMs

internal fun MessageNotice.readFilter(threadId: String): Pair<String, Array<String>>? {
    if (!threadId.startsWith("sys-thread-")) return null
    val thread = threadId.removePrefix("sys-thread-")
    val source = if (mms) "msg_box=1" else "type=1"
    val clause = "_id=? AND date=? AND read=0 AND $source"
    val args = arrayOf(row.toString(), providerDate.toString())
    if (mms && thread == messageId) return "$clause AND (thread_id IS NULL OR thread_id=0)" to args
    val id = thread.toLongOrNull()?.takeIf { it > 0 } ?: return null
    return "$clause AND thread_id=?" to (args + id.toString())
}

internal data class MessageRows(val rows: List<RawSmsRow>, val more: Boolean, val earlier: Boolean)

internal fun loadMessageRows(
    limit: Int, activeThreadId: String?, target: MessageNotice?,
    read: (MessageQuery) -> List<RawSmsRow>,
): MessageRows {
    require(limit in 1 until Int.MAX_VALUE)
    val rows = linkedMapOf<String, RawSmsRow>()
    fun page(thread: Long?): Boolean {
        var more = false
        for (mms in listOf(false, true)) {
            val batch = read(MessageQuery(mms, limit + 1, thread))
            if (batch.size > limit) more = true
            batch.take(limit).forEach { rows[it.id] = it }
        }
        return more
    }
    val more = page(null)
    val anchor = target?.let { notice ->
        rows.values.firstOrNull { it.notice == notice }
            ?: read(MessageQuery(notice.mms, 1, target = notice)).singleOrNull()?.takeIf { it.notice == notice }
    }
    if (anchor != null) rows[anchor.id] = anchor
    val focused = anchor?.threadId ?: activeThreadId?.removePrefix("sys-thread-")
    val thread = focused?.toLongOrNull()?.takeIf { it > 0 }
    val earlier = more && thread != null && page(thread)
    return MessageRows(rows.values.toList(), more, earlier)
}

package ai.eliza.plugins.messages

/** Native host access to the pinned Eliza send journal and its one-shot dispatch planner. */
internal class ReviewedCarrierJournal(storage: SmsSendJournal.Storage, private val boot: Long) {
    private val journal = SmsSendJournal(storage).apply { reconcile(boot, false) }

    @Synchronized
    fun planSms(
        operation: String, recipient: String, text: String, subscription: Int, now: Long, divide: () -> List<String>,
    ): List<String>? {
        val plan = ReviewedSmsSendCore.plan(
            journal, operation, arrayOf(recipient), text, subscription, true, divide, now, boot,
        )
        return plan.parts.takeIf { plan.dispatch() }
    }

    @Synchronized
    fun planMms(
        operation: String, recipients: Array<String>, text: String,
        attachments: Array<SmsSendJournal.Attachment>, subscription: Int, now: Long,
    ): Boolean {
        if (journal.known(operation)) return false
        journal.beginMmsDispatch(operation, recipients, text, attachments, subscription, now, boot)
        return true
    }

    fun bind(operation: String, row: Long) = journal.providerRow(operation, 0, row)
    fun denied(operation: String) = journal.denyUnstartedDispatch(operation)
    fun returned(operation: String, submitted: Boolean) = ReviewedSmsSendCore.returned(journal, operation, submitted)

    @Synchronized
    fun result(operation: String, index: Int, success: Boolean): LongArray? {
        ReviewedSmsSendCore.receipt(journal, operation, index, success)
        return journal.settledRow(operation, index)
    }

    fun status(operation: String): String? = journal.get(operation)?.status()
}

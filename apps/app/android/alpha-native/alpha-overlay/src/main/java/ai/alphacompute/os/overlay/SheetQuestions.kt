// spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
package ai.alphacompute.os.overlay

import ai.alphacompute.nativeapp.common.ipc.ReplyQuestions
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol.BrokerChatOutcome
import ai.alphacompute.os.overlay.model.AssistSheetState
import ai.alphacompute.os.overlay.model.AssistTurn
import ai.alphacompute.os.overlay.model.OverlayRichTextParser

internal class SheetQuestions {
    private val questions = ReplyQuestions()

    class Answer(val value: String, private val release: () -> Boolean) {
        private var settled = false

        fun returnIfUnsent(outcome: BrokerChatOutcome): Boolean {
            if (settled) return false
            settled = true
            val refused = outcome is BrokerChatOutcome.Unavailable ||
                outcome is BrokerChatOutcome.Failed && outcome.canRetry && outcome.receipts.isEmpty()
            return refused && release()
        }
    }

    fun offer(owner: ResidentSession?, chat: String?, foreground: Any?, state: AssistSheetState): Offer? {
        if (owner == null || chat.isNullOrBlank() || foreground == null || !state.canAnswerQuestion) return null
        val turn = state.turns.lastOrNull() ?: return null
        if (turn.isPending || turn.isLocal || turn.isError || turn.pendingEmail || turn.answer.isBlank()) return null
        return Offer(owner, chat, foreground, state.conversationVisit, turn)
    }

    inner class Offer internal constructor(
        private val owner: ResidentSession,
        private val chat: String,
        private val foreground: Any,
        private val visit: Long,
        private val turn: AssistTurn,
    ) {
        fun available(name: String) = questions.available(owner, name)

        fun take(
            session: ResidentSession?,
            conversation: String?,
            window: Any?,
            state: AssistSheetState,
            shown: AssistTurn,
            name: String,
            option: Int,
        ): Answer? {
            if (session !== owner || chat != conversation || window !== foreground || state.conversationVisit != visit ||
                !state.canAnswerQuestion || shown !== turn || state.turns.lastOrNull() !== turn || !available(name)
            ) return null
            val choice = OverlayRichTextParser.parse(turn.answer, streaming = false).choices.singleOrNull { it.name == name }
                ?: return null
            val selected = choice.options.getOrNull(option) ?: return null
            val release = questions.take(owner, name) ?: return null
            return Answer(selected.value, release)
        }
    }
}

internal val AssistSheetState.canAnswerQuestion: Boolean
    get() = brokerConnected && plainDraft && composerText.isEmpty() && readingAloudTurnId == null &&
        selectedActionMessageKey == null && activeContext?.isSensitive != true && turns.none { it.isPending }

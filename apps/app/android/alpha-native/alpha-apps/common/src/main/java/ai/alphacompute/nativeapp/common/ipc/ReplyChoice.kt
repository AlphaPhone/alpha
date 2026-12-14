// spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.AlphaIpcContract

data class ReplyOption(val value: String, val label: String)

data class ReplyChoice(val id: String, val options: List<ReplyOption>, val scope: String) {
    val name: String get() = if (scope.isEmpty()) id else "$scope/$id"

    companion object {
        private val block = Regex("""(?ims)^[ \t]*\[CHOICE(?::([A-Za-z0-9._:-]{1,160}))?(?:[ \t]+id=([A-Za-z0-9._:-]{1,128}))?(?:[ \t]+allow_custom)?[ \t]*\][ \t]*\r?\n(.*?)^[ \t]*\[/CHOICE\][ \t]*$""")
        private val row = Regex("""([^=\n]{1,500})=([^=\n]{1,80})""")

        fun extract(prose: String, choices: MutableList<ReplyChoice>): String = block.replace(prose) { match ->
            val (scope, id, body) = match.destructured
            if (id.isNotEmpty()) choices += ReplyChoice(id, options(body), scope)
            ""
        }

        fun offered(choices: List<ReplyChoice>): List<ReplyChoice> {
            if (choices.isEmpty()) return emptyList()
            val counts = choices.groupingBy { it.name }.eachCount()
            return choices.filter { counts[it.name] == 1 && it.options.size >= 2 }
        }

        private fun options(body: String): List<ReplyOption> {
            val values = mutableSetOf<String>()
            val labels = mutableSetOf<String>()
            return body.removeSuffix("\n").removeSuffix("\r").lines().map { line ->
                val match = row.matchEntire(line.trim()) ?: return emptyList()
                val value = match.groupValues[1].trim()
                val label = match.groupValues[2].trim()
                if (AlphaIpcContract.isScreenCommandChoice(value)) return emptyList()
                if (value.isEmpty() || label.isEmpty() || !values.add(value) || !labels.add(label.lowercase())) return emptyList()
                ReplyOption(value, label)
            }
        }
    }
}

/** Keeps only scoped question names for this process. A late refusal cannot reopen a newer answer. */
class ReplyQuestions {
    private data class Key(val owner: String, val epoch: Long, val name: String)
    private val answered = mutableMapOf<Key, Any>()

    fun available(session: ResidentSession, name: String): Boolean =
        name.isNotBlank() && Key(session.ownerScope, session.epoch, name) !in answered

    fun take(session: ResidentSession, name: String): (() -> Boolean)? {
        if (!available(session, name)) return null
        val key = Key(session.ownerScope, session.epoch, name)
        val ticket = Any()
        answered[key] = ticket
        return { answered.remove(key, ticket) }
    }
}

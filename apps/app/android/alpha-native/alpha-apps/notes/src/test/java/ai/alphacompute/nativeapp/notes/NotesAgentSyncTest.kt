package ai.alphacompute.nativeapp.notes

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BinderJsonCodec
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesAgentSyncTest {

    private fun noteRow(id: String, title: String, body: String, fields: String = "") =
        """{"id":"$id","title":"$title","body":"$body","color":"yellow"$fields,"createdAt":"2026-12-08T18:00:00Z","updatedAt":"2026-12-08T18:00:00Z"}"""

    private fun stateOf(revision: Int, active: String, deleted: String = ""): String {
        val trash = if (deleted.isEmpty()) "" else """{"note":$deleted,"deletedAt":"2026-12-08T18:02:00Z"}"""
        return """{"notes":[$active],"revision":$revision,"trash":[$trash]}"""
    }

    private fun committed(state: String, note: String) =
        """{"requestId":"notes-fixture","success":true,"result":{"success":true,"text":"Saved","state":$state,"data":{"note":$note}}}"""

    private class FakeNotesBrokerProbe(
        var connected: Boolean = true,
        var handler: suspend (BrokerRequestFrame) -> BrokerResponseFrame? = { null },
    ) : BinderBrokerProbe {
        val requests = mutableListOf<BrokerRequestFrame>()
        private var onConnectedCallback: ((String?) -> Unit)? = null
        override val isConnected: Boolean
            get() = connected

        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean {
            onConnectedCallback = onConnected
            if (connected) {
                onConnected("""{"model":"Gemma 4 E2B"}""")
            }
            return true
        }

        fun simulateConnected() {
            connected = true
            onConnectedCallback?.invoke("""{"model":"Gemma 4 E2B"}""")
        }

        override fun unbind() = Unit

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
            requests += frame
            return handler(frame)
        }
    }

    @Test
    fun phoneNotesStayReadableWithoutAutomaticUploadEvenWhileConnected() = runTest {
        val probe = FakeNotesBrokerProbe()
        val transport = ResilientAlphaAgentTransport(probe).apply { connect() }
        val persistence = InMemoryNotesPersistence()
        val id = NotesStore(transport, persistence).createNote(initialBody = "Private draft")
        val reopened = NotesStore(transport, persistence)
        assertEquals("Private draft", reopened.uiState.value.notes.single().body)
        assertFalse(reopened.syncWithAgent())
        assertFalse(reopened.pushUpsert(id))
        assertTrue(probe.requests.isEmpty())
    }

    @Test
    fun noteAndRecordingStorageSeparateAccountsButSurviveRestart() {
        fun session(owner: String, epoch: Long) = requireNotNull(
            ResidentSession.read("""{"state":"running","ownerScope":"${owner.repeat(64)}","epoch":$epoch}"""),
        )
        for (name in listOf(NotesDbSchema.DB_NAME, "voice_notes")) {
            val first = notesStorageName(name, session("a", 1))
            assertEquals(name, notesStorageName(name, null))
            assertFalse(first == name)
            assertEquals(first, notesStorageName(name, session("a", 3)))
            assertFalse(first == notesStorageName(name, session("b", 2)))
        }
    }

    private fun buildStore(
        probe: FakeNotesBrokerProbe,
        persistence: InMemoryNotesPersistence = InMemoryNotesPersistence(),
        events: MutableList<NotesSyncEvent> = mutableListOf(),
        eraseClip: (String) -> Boolean = { false },
    ): NotesStore {
        val transport = ResilientAlphaAgentTransport(probe = probe)
        return NotesStore(
            transport = transport,
            persistence = persistence,
            agentClient = NotesAgentClient(probe = probe, nowEpochSecProvider = { 1_765_240_000L }),
            eraseDeviceClip = eraseClip,
            onSyncEvent = { events += it },
        )
    }

    private inner class FakeNotesAgent {
        inner class Row(val id: String, var title: String = "", var body: String = "", var format: NJsonValue? = null) {
            var changed = false
            val content get() = title + body
            fun json() = noteRow(
                id, BinderJsonCodec.escape(title), BinderJsonCodec.escape(body),
                format?.let { ""","format":${render(it)}""" }.orEmpty(),
            ).let { if (changed) it.replace(""""updatedAt":"2026-12-08T18:00:00Z"""", """"updatedAt":"2026-12-08T18:00:00.500Z"""") else it }
        }

        var revision = 0
        val notes = mutableListOf<Row>()
        val trash = mutableListOf<Row>()
        var loseReply = false
        var hold: CompletableDeferred<Unit>? = null
        private val created = mutableMapOf<String, Row>()
        val probe = FakeNotesBrokerProbe(handler = ::answer)

        private fun render(value: NJsonValue): String = when (value) {
            is NJsonValue.Obj -> value.entries.entries.joinToString(",", "{", "}") { (key, item) -> "\"$key\":${render(item)}" }
            is NJsonValue.Arr -> value.items.joinToString(",", "[", "]", transform = ::render)
            is NJsonValue.Str -> "\"${BinderJsonCodec.escape(value.value)}\""
            is NJsonValue.Num -> value.raw
            is NJsonValue.Bool -> value.value.toString()
            NJsonValue.Null -> "null"
        }

        private fun state() = """{"notes":[${notes.joinToString(",") { it.json() }}],"revision":$revision,"trash":[${
            trash.joinToString(",") { """{"note":${it.json()},"deletedAt":"2026-12-08T18:02:00Z"}""" }
        }]}"""

        fun write(row: Row, content: String): Boolean {
            if (content.isBlank()) return false
            val newline = content.indexOf('\n', content.indexOfFirst { !it.isWhitespace() })
            val title = (if (newline < 0) content else content.take(newline)).take(240)
            if (content.length - title.length > 20_001) return false
            row.changed = row.content.isNotEmpty()
            row.title = title
            row.body = content.drop(title.length)
            return true
        }

        private suspend fun answer(frame: BrokerRequestFrame): BrokerResponseFrame? {
            fun reply(status: Int, body: String = "{}") = BrokerResponseFrame(frame.callId, status, body)
            if (frame.method == "GET") return reply(200, """{"success":true,"data":${state()}}""")
            val request = (NotesJsonParser.parse(frame.bodyJson) as NJsonValue.Obj).entries
            val params = (request["params"] as? NJsonValue.Obj)?.entries ?: request
            fun text(key: String) = (params[key] as? NJsonValue.Str)?.value
            val expected = (params["expectedRevision"] as? NJsonValue.Num)?.asInt()
            if (expected != null && expected != revision) return reply(409)
            if (frame.path == NotesApiRoutes.TRASH_ERASE) {
                trash.removeAll { it.id == text("id") }
                revision++
                return reply(200, """{"success":true,"data":{"erased":1,"recordingCleanup":[],"state":${state()}}}""")
            }
            var said = "Saved"
            val row = when ((request["capability"] as NJsonValue.Str).value) {
                "create-note" -> created[text("creationId")]?.also { said = "Already saved ${it.title}" }
                    ?: Row("agent-${revision + 1}", format = params["format"]).also {
                        if (!write(it, text("content").orEmpty())) return reply(400)
                        created[text("creationId").orEmpty()] = it
                        notes += it
                        revision++
                    }
                "update-note" -> (notes.singleOrNull { it.id == text("id") } ?: return reply(404)).also {
                    if ("content" in params && !write(it, text("content").orEmpty())) return reply(400)
                    it.format = params["format"] ?: it.format
                    it.changed = true
                    revision++
                }
                else -> {
                    val deleting = (request["capability"] as NJsonValue.Str).value == "delete-note"
                    val (from, to) = if (deleting) notes to trash else trash to notes
                    val moved = from.singleOrNull { it.id == text("id") } ?: return reply(404)
                    from -= moved
                    to += moved
                    revision++
                    moved
                }
            }
            val answer = reply(200, committed(state(), row.json()).replace("\"Saved\"", "\"${BinderJsonCodec.escape(said)}\""))
            hold?.await()
            return answer.takeUnless { loseReply }
        }
    }

    // spec/app/notes/editor.md, "Unsaved edits leave the editor only by the owner's choice, or for the phone to keep for their owner"
    @Test
    fun aSaveLeavesTheWordsInTheOpenEditorAsTheyWereTyped() = runTest {
        val agent = FakeNotesAgent()
        val store = buildStore(agent.probe)
        fun words() = store.uiState.value.editingNote?.let { it.title to it.body }
        suspend fun save() = assertTrue(store.pushUpsert(requireNotNull(store.uiState.value.editingNoteId)))
        store.updateNoteBody(store.createNote(), "Buy milk")
        save()
        assertTrue(store.syncWithAgent())
        assertEquals("" to "Buy milk", words())
        val id = requireNotNull(store.uiState.value.editingNoteId)
        store.updateNoteBody(id, "Buy milk and eggs\nToday")
        save()
        assertEquals("Buy milk and eggs\nToday", agent.notes.single().content)
        store.updateNoteTitle(id, "Shopping ")
        save()
        assertEquals("Shopping " to "Buy milk and eggs\nToday", words())
        assertEquals("Shopping\nBuy milk and eggs\nToday", agent.notes.single().content)
        store.updateNoteTitle(id, "")
        store.updateNoteBody(id, "\n")
        save()
        assertEquals("" to "\n", words())
        agent.write(agent.notes.single(), "Alpha\nwrote this")
        agent.revision++
        assertTrue(store.syncWithAgent())
        assertEquals("Alpha" to "wrote this", words())
        store.closeEditor()

        store.updateNoteBody(store.createNote(), "Buy milk")
        val held = CompletableDeferred<Unit>()
        agent.hold = held
        val sync = launch(start = CoroutineStart.UNDISPATCHED) { store.syncWithAgent() }
        store.updateNoteBody(requireNotNull(store.uiState.value.editingNoteId), "Buy milk and eggs")
        held.complete(Unit)
        sync.join()
        save()
        assertEquals("" to "Buy milk and eggs", words())
        assertEquals("Buy milk and eggs", agent.notes.last().content)
    }

    // spec/app/notes/editor.md, "A save lands, finds a newer revision, finds the note deleted, or fails, and only the phone's answer to the last save counts"
    @Test
    fun aFirstSaveSentAgainWithMoreWordsKeepsOneNoteAndSendsThemAll() = runTest {
        for (imported in listOf(false, true)) {
            val agent = FakeNotesAgent()
            val store = buildStore(agent.probe)
            val id = store.createNote()
            store.updateNoteBody(id, "Call")
            agent.hold = CompletableDeferred()
            val cut = launch(start = CoroutineStart.UNDISPATCHED) { store.pushUpsert(id) }
            cut.cancel()
            cut.join()
            agent.hold = null
            store.updateNoteBody(id, "Call the plumber")
            if (imported) assertTrue(store.pushUpsert(store.createNote(initialTitle = "Other", openInEditor = false)))
            assertTrue(store.pushUpsert(id))
            assertEquals("agent-1", store.uiState.value.editingNoteId)
            assertTrue(store.pushUpsert("agent-1"))
            assertEquals("Call the plumber", agent.notes.first().content)
            assertEquals("Call the plumber", store.uiState.value.editingNote?.body)
            assertEquals(agent.notes.map { it.id }.toSet(), store.uiState.value.notes.map { it.id }.toSet())
            assertTrue(store.pendingDirtyNoteIds().isEmpty())
        }
        val call = "Call the plumber"
        val wanted = mapOf(
            "titled" to listOf("Todo\n$call"),
            "added there" to listOf("$call\nNumber is 555"),
            "rewritten there" to listOf("Call Ann", call),
            "both" to listOf("$call\nNumber is 555", "Todo\n$call"),
            "shortened" to listOf("$call\nNumber is 555", "Call"),
            "copy edited" to listOf("Mine", call),
            "copy deleted" to listOf("Todo\n$call"),
        )
        for ((case, contents) in wanted) for (imported in listOf(false, true)) {
            if (!imported && case.startsWith("copy")) continue
            val agent = FakeNotesAgent()
            val store = buildStore(agent.probe)
            val id = store.createNote()
            store.updateNoteBody(id, call)
            agent.loseReply = true
            assertFalse(store.pushUpsert(id))
            agent.loseReply = false
            val other = store.createNote(initialTitle = "Other", openInEditor = false)
            if (imported) assertTrue(store.pushUpsert(other)) else store.deleteNote(other)
            if (case.endsWith("there") || case == "both" || case == "shortened") {
                assertTrue(agent.write(agent.notes.first(), contents.first()))
                agent.revision++
            }
            if (case in setOf("titled", "both", "copy deleted")) store.updateNoteTitle(id, "Todo")
            if (case == "shortened") store.updateNoteBody(id, "Call")
            if (case == "copy edited") store.updateNoteTitle("agent-1", "Mine")
            if (case == "copy deleted") {
                store.deleteNote("agent-1")
                assertTrue(store.pushDelete("agent-1"))
                assertTrue(store.pushUpsert(id))
                assertEquals(setOf("agent-1"), store.uiState.value.deletedElsewhere)
                store.openNote("agent-1")
                assertTrue(store.keepAsNew(requireNotNull(store.uiState.value.editingNote)))
            }
            repeat(3) { store.syncWithAgent() }
            val label = "$case, imported: $imported"
            assertTrue(label, store.syncWithAgent())
            assertEquals(label, contents.toSet(), agent.notes.map { it.content }.toSet() - "Other")
            assertEquals(label, contents.size + if (imported) 1 else 0, agent.notes.size)
            assertEquals(label, agent.notes.map { it.id }.toSet(), store.uiState.value.notes.map { it.id }.toSet())
            assertTrue(label, store.pendingDirtyNoteIds().isEmpty())
        }
    }

    // spec/app/notes/trash.md, "Only the owner deletes a note, from the editor, and only when nothing else is being done; deleting moves it to Recently deleted"
    @Test
    fun aNoteTheAgentRefusesDoesNotStopTheOthersFromBeingDeleted() = runTest {
        val agent = FakeNotesAgent()
        agent.notes += listOf(agent.Row("long-1", "Long"), agent.Row("other-1", "Other"))
        agent.revision = 1
        val store = buildStore(agent.probe)
        assertTrue(store.syncWithAgent())
        store.updateNoteBody("long-1", "a".repeat(20_002))
        assertFalse(store.syncWithAgent())
        assertEquals(1, store.uiState.value.displayedRevision)
        store.deleteNote("other-1")
        assertTrue(store.pushDelete("other-1"))
        assertFalse(store.syncWithAgent())
        assertTrue(store.eraseTrashedNote("other-1", "2026-12-08T18:02:00Z"))
        assertEquals(listOf("long-1"), store.pendingDirtyNoteIds())
        store.updateNoteTitle("long-1", "")
        store.updateNoteBody("long-1", " \n")
        assertTrue(store.syncWithAgent())
        assertEquals("Untitled", agent.notes.single().content)
    }

    // spec/app/notes/editor.md, "When the note was deleted meanwhile, only the owner keeps the draft as a new note or discards it"
    @Test
    fun anEditedNoteDeletedElsewhereWaitsForTheOwnerWithoutStoppingTheOthers() = runTest {
        for (choice in listOf("keep", "discard", "undo", "open")) {
            val agent = FakeNotesAgent()
            agent.notes += listOf(agent.Row("gone-1", "Plan"), agent.Row("other-1", "Other"))
            agent.revision = 1
            val disk = InMemoryNotesPersistence()
            var store = buildStore(agent.probe, disk)
            assertTrue(store.syncWithAgent())
            store.openNote("gone-1")
            store.updateNoteBody("gone-1", "My words")
            agent.trash += agent.notes.removeAt(0)
            agent.revision++
            if (choice == "open") {
                assertFalse(store.pushUpsert("gone-1"))
            } else {
                store = buildStore(agent.probe, disk)
                repeat(2) { assertFalse(store.syncWithAgent()) }
                store.deleteNote("other-1")
                assertTrue(store.pushDelete("other-1"))
                store.openNote("gone-1")
            }
            assertEquals("My words", store.uiState.value.editingNote?.body)
            assertEquals(setOf("gone-1"), store.uiState.value.deletedElsewhere)
            assertFalse("gone-1" in agent.notes.map { it.id })
            if (choice == "keep" || choice == "open") {
                assertTrue(store.keepAsNew(requireNotNull(store.uiState.value.editingNote)))
            } else {
                store.deleteNote("gone-1")
                assertTrue(store.uiState.value.notes.isEmpty())
                if (choice == "undo") store.undoDelete()
            }
            assertTrue(store.syncWithAgent())
            val mine = agent.notes.filter { it.content == "Plan\nMy words" }
            assertEquals(if (choice == "discard") 0 else 1, mine.size)
            assertEquals(agent.notes.map { it.id }, store.uiState.value.notes.map { it.id })
            assertEquals(agent.notes.map { it.id }, disk.loadAll().map { it.id })
            assertTrue("gone-1" in agent.trash.map { it.id })
            assertTrue(store.pendingDirtyNoteIds().isEmpty())
        }
    }

    // spec/app/notes/trash.md, "Story: Delete a note and get it back"; spec/app/notes/trash.md, "The recording of an erased voice note is erased after it, and its outcome is kept honestly"
    @Test
    fun aDeletedAccountNoteKeepsItsRecordingUntilItIsErased() = runTest {
        for (elsewhere in listOf(false, true)) {
            val agent = FakeNotesAgent()
            agent.notes += agent.Row("voice-1", "Talk")
            agent.revision = 1
            val disk = InMemoryNotesPersistence()
            val erased = mutableListOf<String>()
            var store = buildStore(agent.probe, disk, eraseClip = { erased += it; erased.size > 1 })
            assertTrue(store.syncWithAgent())
            store.openNote("voice-1")
            store.beginVoiceRecording("voice-1")
            val clip = requireNotNull(store.finishVoiceRecording("voice-1", "/voice_clip.aac", 900L, "clip"))
            suspend fun delete() {
                if (elsewhere) {
                    agent.trash += agent.notes.removeAt(0)
                    agent.revision++
                } else {
                    store.deleteNote("voice-1")
                    assertTrue(store.pushDelete("voice-1"))
                    store.dismissUndoDelete()
                }
                store = buildStore(agent.probe, disk, eraseClip = { erased += it; erased.size > 1 })
                assertTrue(store.syncWithAgent())
                assertTrue(store.uiState.value.notes.isEmpty())
            }
            delete()
            assertTrue(store.restoreTrashedNote("voice-1", "2026-12-08T18:02:00Z"))
            assertEquals(listOf(clip), store.uiState.value.notes.single().voiceClips)
            assertEquals(listOf(clip), disk.loadAll().single().voiceClips)
            assertTrue(erased.isEmpty())
            delete()
            assertTrue(store.eraseTrashedNote("voice-1", "2026-12-08T18:02:00Z"))
            assertTrue(store.syncWithAgent())
            assertTrue(store.syncWithAgent())
            assertEquals(listOf(clip.filePath, clip.filePath), erased)
        }
        val agent = FakeNotesAgent()
        val erased = mutableListOf<String>()
        val store = buildStore(agent.probe, eraseClip = { erased += it; true })
        val id = store.createNote(initialTitle = "Talk")
        store.beginVoiceRecording(id)
        val clip = requireNotNull(store.finishVoiceRecording(id, "/voice_clip.aac", 900L, "clip"))
        store.deleteNote(id)
        store.undoDelete()
        val held = CompletableDeferred<Unit>()
        agent.hold = held
        val saving = launch(start = CoroutineStart.UNDISPATCHED) { store.pushUpsert(id) }
        store.deleteNote(id)
        held.complete(Unit)
        saving.join()
        assertTrue(store.pushDelete("agent-1"))
        store.dismissUndoDelete()
        assertTrue(store.syncWithAgent())
        assertTrue(erased.isEmpty())
        assertTrue(store.restoreTrashedNote("agent-1", "2026-12-08T18:02:00Z"))
        assertEquals(listOf(clip), store.uiState.value.notes.single().voiceClips)
        store.deleteNote("agent-1")
        assertTrue(store.pushDelete("agent-1"))
        store.dismissUndoDelete()
        assertTrue(store.eraseTrashedNote("agent-1", "2026-12-08T18:02:00Z"))
        assertEquals(listOf(clip.filePath), erased)
    }

    @Test
    fun partialInvalidOrOlderReadsCannotEraseTheLastCompleteCollection() = runTest {
        val row = noteRow("saved-1", "Retain", "Body")
        val valid = stateOf(8, row)
        var reply = """{"success":true,"data":$valid}"""
        val probe = FakeNotesBrokerProbe { BrokerResponseFrame(it.callId, 200, reply) }
        val disk = InMemoryNotesPersistence()
        assertTrue(buildStore(probe, disk).syncWithAgent())
        val store = buildStore(probe, disk)
        for (invalid in listOf(
            stateOf(7, ""), stateOf(8, ""), stateOf(9, "$row,{}"), stateOf(9, "$row,$row"),
            stateOf(9, row, row), stateOf(9, row.replace("Body", "raw\nline")),
            """{"notes":null,"revision":9}""", """{"notes":{},"revision":9}""", """{"notes":[]}""",
            """{"notes":[],"revision":9.5}""", """{"notes":[],"revision":9,"revision":10}""",
            """{"notes":[],"revision":999999999999}""", """{"notes":[],"revision":9,"trash":[null]}""",
            """{"notes":[],"revision":9,"extra":""" + "[".repeat(1000) + "]".repeat(1000) + "}",
        )) {
            reply = """{"success":true,"data":$invalid}"""
            assertFalse(invalid.take(120), store.syncWithAgent())
            assertEquals("Retain", disk.loadAll().single().title)
            assertEquals("saved-1", store.uiState.value.notes.single().id)
        }
        reply = """{"success":false,"data":${stateOf(9, "")}}"""
        assertFalse(store.syncWithAgent())
        reply = """{"success":true,"data":${stateOf(9, "")}}"""
        assertTrue(store.syncWithAgent())
        assertTrue(disk.loadAll().isEmpty())
    }

    @Test
    fun unconfirmedOrForeignUpdateReceiptsRetainTheDirtyCopyAfterClosingAndRestart() = runTest {
        val original = noteRow("saved-1", "Title", "Old")
        val changed = noteRow("saved-1", "Title", "New")
        val foreign = noteRow("saved-2", "Other", "Other data")
        var current = stateOf(4, original)
        var reply = "{}"
        val probe = FakeNotesBrokerProbe { frame ->
            val body = if (frame.method == "GET") """{"success":true,"data":$current}""" else reply
            BrokerResponseFrame(frame.callId, 200, body)
        }
        val disk = InMemoryNotesPersistence()
        val store = buildStore(probe, disk)
        assertTrue(store.syncWithAgent())
        store.openNote("saved-1")
        store.updateNoteBody("saved-1", "New")
        store.closeEditor()
        val saved = committed(stateOf(6, changed), changed)
        for (unexpected in listOf(
            "{}", """{"success":false}""", saved.replace("true", "false"),
            saved.replace(""""text":"Saved",""", ""), saved.replace(""""requestId":"notes-fixture",""", ""),
            committed(stateOf(6, foreign), foreign), committed(stateOf(6, original), changed),
            committed(stateOf(4, changed), changed), committed(stateOf(6, "", changed), changed),
        )) {
            reply = unexpected
            assertFalse(store.pushUpsert("saved-1"))
            assertEquals(listOf("saved-1"), store.pendingDirtyNoteIds())
            assertEquals("New", disk.loadAll().single().body)
        }
        current = stateOf(5, "")
        val restored = buildStore(probe, disk)
        assertFalse(restored.syncWithAgent())
        assertEquals("New", restored.uiState.value.notes.single().body)
        assertEquals(listOf("saved-1"), restored.pendingDirtyNoteIds())
        reply = saved
        val sent = probe.requests.count { it.method == "POST" }
        assertFalse(restored.pushUpsert("saved-1"))
        assertEquals(sent, probe.requests.count { it.method == "POST" })
        current = stateOf(6, original)
        reply = committed(stateOf(7, changed), changed)
        assertTrue(restored.syncWithAgent())
        assertTrue(restored.pendingDirtyNoteIds().isEmpty())
        assertTrue(probe.requests.none { it.bodyJson.orEmpty().contains("create-note") })
    }

    private fun updateParams(frame: BrokerRequestFrame): Map<String, NJsonValue> {
        val request = NotesJsonParser.parse(frame.bodyJson) as NJsonValue.Obj
        assertEquals(NJsonValue.Str("update-note"), request.entries["capability"])
        return (request.entries["params"] as NJsonValue.Obj).entries
    }

    @Test
    fun pinAfterRestartRebasesOnTheCurrentVoiceRecordingWithoutWritingItsProjectedTranscript() = runTest {
        var revision = 3
        var mutations = 0
        fun format(pinned: Boolean): String {
            val audio = """{"id":"clip-$revision","transcript":"Read $revision","duration":1200}"""
            val parts = """"lines":[{"t":"Read $revision","at":0}],"summary":["Brief"],"actions":[{"t":"Next","done":false}]"""
            return """{"kind":"voice","data":{"audio":$audio,$parts,"pinned":$pinned,"origin":{"tags":[null,"a\"b\nc",1.25]}}}"""
        }
        fun row(pinned: Boolean) = noteRow("voice-1", "Title $revision", "", ""","format":${format(pinned)}""")
        val probe = FakeNotesBrokerProbe { frame ->
            if (frame.method == "GET") {
                BrokerResponseFrame(frame.callId, 200, """{"success":true,"data":${stateOf(revision, row(false))}}""")
            } else {
                val params = updateParams(frame)
                assertEquals(setOf("id", "format", "expectedRevision"), params.keys)
                assertEquals(NJsonValue.Num(revision.toString()), params["expectedRevision"])
                assertEquals(NotesJsonParser.parse(format(true)), params["format"])
                if (++mutations == 1) {
                    revision = 7
                    BrokerResponseFrame(frame.callId, 409, "{}")
                } else {
                    val saved = row(true)
                    BrokerResponseFrame(frame.callId, 200, committed(stateOf(revision + 1, saved), saved))
                }
            }
        }
        val disk = InMemoryNotesPersistence()
        val first = buildStore(probe, disk)
        assertTrue(first.syncWithAgent())
        assertEquals("Read 3", first.uiState.value.notes.single().body)
        first.togglePin("voice-1")
        val restored = buildStore(probe, disk)
        assertTrue(restored.pushUpsert("voice-1"))
        assertEquals(2, mutations)
        val saved = restored.uiState.value.notes.single()
        assertTrue(saved.isPinned)
        assertEquals("Title 7", saved.title)
        assertEquals("Read 7", saved.body)
        assertTrue(restored.pendingDirtyNoteIds().isEmpty())
    }

    @Test
    fun movingAWebClipRejectsAFlattenedReceiptAndKeepsTheLinkAndPageOrigin() = runTest {
        val clip = """"url":"https://example.org","clips":["quote"],"origin":{"page":"Guide"}"""
        fun format(folder: String) = """{"kind":"link","data":{$clip,$folder}}"""
        val original = format(""""folderId":"old","folderName":"Saved"""")
        val row = noteRow("link-1", "Bookmark", "", ""","format":$original""")
        var target = ""
        var flatten = true
        val probe = FakeNotesBrokerProbe { frame ->
            if (frame.method == "GET") {
                BrokerResponseFrame(frame.callId, 200, """{"success":true,"data":${stateOf(3, row)}}""")
            } else {
                val params = updateParams(frame)
                assertFalse("content" in params)
                val expected = format(""""folderId":"$target"""")
                assertEquals(NotesJsonParser.parse(expected), params["format"])
                val received = if (flatten) """{"kind":"text","data":{"folderId":"$target"}}""" else expected
                val saved = row.replace(original, received)
                BrokerResponseFrame(frame.callId, 200, committed(stateOf(4, saved), saved))
            }
        }
        val store = buildStore(probe)
        assertTrue(store.syncWithAgent())
        target = requireNotNull(store.createFolder("Trips")).id
        assertTrue(store.moveNoteToFolder("link-1", target))
        assertFalse(store.pushUpsert("link-1"))
        assertEquals(listOf("link-1"), store.pendingDirtyNoteIds())
        flatten = false
        assertTrue(store.pushUpsert("link-1"))
        val saved = store.uiState.value.notes.single()
        assertEquals(target, saved.folderId)
        assertEquals("https://example.org\n\nquote", saved.body)
    }

    @Test
    fun checklistAndTitleEditsPreserveItemExtensionsAndUseOnlyAuthoredText() {
        val items = """{"kind":"list","data":{"items":[{"id":"a","t":"Buy","done":false,"position":4}],"source":"import"}}"""
        val link = """{"kind":"link","data":{"url":"https://example.org","clips":["excerpt"]}}"""
        val listRow = noteRow("list-1", "List", "", ""","format":$items""")
        val linkRow = noteRow("link-1", "Guide", "", ""","format":$link""")
        val state = stateOf(1, "$listRow,$linkRow")
        val snapshot = requireNotNull(NotesJsonCodec.parseStateResponse("""{"success":true,"data":$state}"""))
        fun params(note: NoteEntry, field: NoteField): Map<String, NJsonValue> {
            val update = requireNotNull(NotesJsonCodec.encodeUpdateNoteBody(note, snapshot, setOf(field)))
            val request = NotesJsonParser.parse(update.body) as NJsonValue.Obj
            return (request.entries["params"] as NJsonValue.Obj).entries
        }
        val checked = NotesOrganizer.toggleChecklistItem(snapshot.notes.first(), "a", 100)
        val checklist = params(checked, NoteField.ITEMS)
        assertFalse("content" in checklist)
        assertEquals(NotesJsonParser.parse(items.replace("false", "true")), checklist["format"])
        val clip = snapshot.notes.last()
        val renamed = params(clip.copy(title = "New"), NoteField.TITLE)
        assertEquals(NJsonValue.Str("New"), renamed["content"])
        assertEquals(NotesJsonParser.parse(link), renamed["format"])
        val tinted = params(clip.copy(tint = NoteTint.MIST), NoteField.TINT)
        assertFalse("content" in tinted)
        assertEquals(NJsonValue.Str("slate"), tinted["color"])
        assertEquals(NotesJsonParser.parse(link.replace(""""url"""", """"tint":"MIST","url"""")), tinted["format"])
        val converted = clip.copy(checklist = checked.checklist)
        assertNull(NotesJsonCodec.encodeUpdateNoteBody(converted, snapshot, setOf(NoteField.ITEMS)))

        val appended = """[{"id":"shop-1:1","t":"Eggs","done":false},{"id":"shop-1:2","t":"Bread","done":false},{"t":"Tea","done":false}]"""
        val row = noteRow("shop-1", "Shop", "", ""","format":{"kind":"list","data":{"items":$appended}}""")
        val shared = requireNotNull(NotesJsonCodec.parseStateResponse("""{"success":true,"data":${stateOf(1, row)}}"""))
        val shop = shared.notes.single()
        assertEquals(3, shop.checklist.map { it.id }.toSet().size)
        val ticked = NotesOrganizer.toggleChecklistItem(shop, shop.checklist.last().id, 100)
        assertEquals(listOf("Tea"), ticked.checkedItems.map { it.text })
        assertNotNull(NotesJsonCodec.encodeUpdateNoteBody(ticked, shared, setOf(NoteField.ITEMS))?.body)
        val cached = shop.checklist.map { it.copy(id = "same") }
        val reloaded = NotesDbSchema.deserializeChecklist(NotesDbSchema.serializeChecklist(cached))
        assertEquals(3, reloaded.map { it.id }.toSet().size)
    }

    // spec/app/notes/editor.md, "A new note keeps its creation number until it is saved"
    @Test
    fun aDeferredDeleteWaitsForTheExactCreateAndSurvivesOnlyAfterConfirmation() = runTest {
        val row = noteRow("saved-1", "Short lived", "")
        val sent = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var state = stateOf(0, "")
        val probe = FakeNotesBrokerProbe { frame ->
            val body = when {
                frame.method == "GET" -> """{"success":true,"data":$state}"""
                frame.bodyJson.orEmpty().contains("create-note") -> {
                    sent.complete(Unit)
                    finish.await()
                    state = stateOf(1, row)
                    committed(state, row)
                }
                else -> {
                    assertTrue(frame.bodyJson.orEmpty().contains(""""expectedRevision":1"""))
                    state = stateOf(2, "", row)
                    committed(state, row)
                }
            }
            BrokerResponseFrame(frame.callId, 200, body)
        }
        val disk = InMemoryNotesPersistence()
        val store = buildStore(probe, disk)
        val id = store.createNote(initialTitle = "Short lived", openInEditor = false)
        val saving = async { store.pushUpsert(id) }
        sent.await()
        store.deleteNote(id)
        assertTrue(store.waitingToDelete(id))
        assertEquals(id, disk.loadAll().single().id)
        finish.complete(Unit)
        assertTrue(saving.await())
        assertTrue(disk.loadAll().isEmpty())
        val reopened = buildStore(probe, disk)
        assertTrue(reopened.syncWithAgent())
        assertEquals("saved-1", reopened.uiState.value.trashedNotes.single().note.id)
        assertTrue(reopened.syncWithAgent())
        assertEquals(1, probe.requests.count { it.bodyJson.orEmpty().contains("delete-note") })
    }

    // spec/app/notes/editor.md, "More over a saved note stays offered while an edit waits to be saved or a save is on its way, and its Share and Delete wait for the save to land"
    @Test
    fun aFailedReplayedOrRetiredCreationDoesNotAuthorizeAnotherDelete() = runTest {
        for (mode in listOf("lost", "replayed", "retired", "changed")) {
            val row = noteRow("saved-1", "Mine", "")
            val sent = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val probe = FakeNotesBrokerProbe { frame ->
                if (frame.method == "GET") {
                    BrokerResponseFrame(frame.callId, 200, """{"success":true,"data":${stateOf(0, "")}}""")
                } else {
                    sent.complete(Unit)
                    finish.await()
                    val answer = committed(stateOf(1, row), row)
                    when (mode) {
                        "lost" -> null
                        "replayed" -> BrokerResponseFrame(frame.callId, 200, answer.replace("Saved", "Already saved Mine"))
                        else -> BrokerResponseFrame(frame.callId, 200, answer)
                    }
                }
            }
            val disk = InMemoryNotesPersistence()
            val events = mutableListOf<NotesSyncEvent>()
            val store = buildStore(probe, disk, events)
            val id = store.createNote(initialTitle = "Mine")
            val saving = async { store.pushUpsert(id) }
            sent.await()
            store.deleteNote(id)
            if (mode == "retired") store.forgetDeferredDelete()
            if (mode == "changed") store.updateNoteTitle(id, "My new edit")
            finish.complete(Unit)
            saving.await()
            assertFalse(store.waitingToDelete(id))
            assertFalse(events.any { it is NotesSyncEvent.Delete })
            assertEquals(if (mode == "changed") "My new edit" else "Mine", disk.loadAll().single().title)
            assertEquals(1, probe.requests.count { it.method == "POST" })
        }
    }

    // spec/app/notes/trash.md, "Only the owner deletes a note, from the editor, and only when nothing else is being done; deleting moves it to Recently deleted"
    @Test
    fun reviewedDeletionNeverAdoptsAChangedRevisionAfterConflictOrRestart() = runTest {
        for (restart in listOf(false, true)) {
            var revision = 3
            val probe = FakeNotesBrokerProbe { frame ->
                if (frame.method == "GET") {
                    val row = noteRow("same", if (revision == 3) "Shown" else "Newer edit", "")
                    BrokerResponseFrame(frame.callId, 200, """{"success":true,"data":${stateOf(revision, row)}}""")
                } else {
                    revision = 4
                    BrokerResponseFrame(frame.callId, 409, "{}")
                }
            }
            val disk = InMemoryNotesPersistence()
            val store = buildStore(probe, disk)
            assertTrue(store.syncWithAgent())
            store.deleteNote("same")
            val current = if (restart) {
                revision = 4
                buildStore(probe, disk).also { it.syncWithAgent() }
            } else {
                assertFalse(store.pushDelete("same"))
                store
            }
            assertEquals("Newer edit", current.uiState.value.notes.single().title)
            assertTrue(current.syncWithAgent())
            assertEquals(if (restart) 0 else 1, probe.requests.count { it.method == "POST" })
            assertEquals("Newer edit", disk.loadAll().single().title)
        }
    }

    @Test
    fun aDelayedCreateCannotResurrectALocallyDeletedNote() = runTest {
        val row = noteRow("saved-1", "Short lived", "")
        val pending = CompletableDeferred<Unit>()
        val sent = CompletableDeferred<Unit>()
        val probe = FakeNotesBrokerProbe { frame ->
            val body = if (frame.method == "GET") """{"success":true,"data":${stateOf(0, "")}}""" else {
                sent.complete(Unit)
                pending.await()
                committed(stateOf(1, row), row)
            }
            BrokerResponseFrame(frame.callId, 200, body)
        }
        val disk = InMemoryNotesPersistence()
        val events = mutableListOf<NotesSyncEvent>()
        val store = buildStore(probe, disk, events)
        val id = store.createNote(initialTitle = "Short lived", openInEditor = false)
        val result = async { store.pushUpsert(id) }
        sent.await()
        store.deleteNote(id)
        pending.complete(Unit)
        assertTrue(result.await())
        assertTrue(store.uiState.value.notes.isEmpty())
        assertTrue(disk.loadAll().isEmpty())
        assertEquals(NotesSyncEvent.Delete("saved-1"), events.last())
        store.undoDelete()
        assertEquals("saved-1", store.uiState.value.notes.single().id)
    }

    // spec/app/notes/trash.md, "Only the owner confirms, only what was shown, and only while storage works"
    @Test
    fun eraseNeverSubstitutesANewerRevisionForTheOwnersReview() = runTest {
        val row = noteRow("saved-1", "Old", "Body")
        var revision = 3
        val probe = FakeNotesBrokerProbe { frame ->
            val state = stateOf(revision, "", row)
            BrokerResponseFrame(frame.callId, 200, """{"success":true,"data":$state}""")
        }
        val store = buildStore(probe)
        assertTrue(store.syncWithAgent())
        val old = store.uiState.value.trashedNotes.single()
        revision++
        assertFalse(store.eraseTrashedNote(old.note.id, old.deletedAtIso))
        assertFalse(store.emptyTrash())
        assertEquals(0, probe.requests.count { it.method == "POST" })
    }

    @Test
    fun staleTrashReviewNeverRestoresOrErasesAReplacementEntry() = runTest {
        val row = noteRow("saved-1", "Old", "Body")
        var state = stateOf(3, "", row)
        val probe = FakeNotesBrokerProbe { frame ->
            if (frame.method == "GET") BrokerResponseFrame(frame.callId, 200, """{"success":true,"data":$state}""")
            else {
                state = stateOf(5, "", row).replace("18:02:00Z", "18:03:00Z")
                BrokerResponseFrame(frame.callId, 409, "{}")
            }
        }
        val store = buildStore(probe)
        assertTrue(store.syncWithAgent())
        val old = store.uiState.value.trashedNotes.single()
        assertFalse(store.restoreTrashedNote(old.note.id, old.deletedAtIso))
        assertFalse(store.eraseTrashedNote(old.note.id, old.deletedAtIso))
        assertFalse(store.emptyTrash())
        assertEquals(1, probe.requests.count { it.method == "POST" })
    }

    @Test
    fun syncPullsAgentCreatedNotesAndRemovesAgentDeletedNotes() = runTest {
        var agentHasQaNote = true
        val probe = FakeNotesBrokerProbe(connected = true) { frame ->
            when {
                frame.method == "GET" && frame.path == NotesApiRoutes.STATE -> {
                    val qaJson = if (agentHasQaNote) {
                        """{"id":"agent-qa-1","title":"Alpha QA Check","body":"\nLive sync verified on Pixel","color":"green","format":{"kind":"text","data":{"pinned":true,"tint":"SAGE"}},"createdAt":"2026-12-08T18:00:00Z","updatedAt":"2026-12-08T18:10:00Z"},"""
                    } else {
                        ""
                    }
                    val listJson = """{"id":"agent-list-2","title":"Groceries","body":"","color":"yellow","format":{"kind":"list","data":{"pinned":false,"items":[{"id":"i1","t":"Oat milk","done":true},{"id":"i2","t":"Espresso beans","done":false}]}},"createdAt":"2026-12-08T17:00:00Z","updatedAt":"2026-12-08T18:05:00Z"}"""
                    val trashJson = """[{"note":{"id":"trash-1","title":"Old Draft","body":"Discarded text","color":"yellow","createdAt":"2026-12-08T12:00:00Z","updatedAt":"2026-12-08T12:00:00Z"},"deletedAt":"2026-12-08T18:01:00Z"}]"""
                    val rev = if (agentHasQaNote) 4 else 5
                    BrokerResponseFrame(
                        callId = frame.callId,
                        status = 200,
                        bodyJson = """{"success":true,"data":{"notes":[$qaJson$listJson],"revision":$rev,"trash":$trashJson}}""",
                    )
                }
                else -> BrokerResponseFrame(frame.callId, 404, """{"error":"not_found"}""")
            }
        }
        val persistence = InMemoryNotesPersistence()
        val store = buildStore(probe, persistence)

        assertTrue(store.syncWithAgent())
        val state = store.uiState.value
        assertEquals(2, state.notes.size)
        val qa = state.notes.first { it.id == "agent-qa-1" }
        assertEquals("Alpha QA Check", qa.title)
        assertEquals("Live sync verified on Pixel", qa.body)
        assertTrue(qa.isPinned)
        assertEquals(NoteTint.SAGE, qa.tint)

        val groceries = state.notes.first { it.id == "agent-list-2" }
        assertEquals(2, groceries.checklist.size)
        assertTrue(groceries.checklist[0].checked)
        assertEquals("Espresso beans", groceries.checklist[1].text)
        assertEquals(1, state.trashedNotes.size)
        assertEquals("Old Draft", state.trashedNotes.single().note.title)
        assertEquals(2, persistence.loadAll().size)

        agentHasQaNote = false
        assertTrue(store.syncWithAgent())
        assertEquals(listOf("agent-list-2"), store.uiState.value.notes.map { it.id })
        assertEquals(listOf("agent-list-2"), persistence.loadAll().map { it.id })
    }

    @Test
    fun localCreateEditDeleteUndoAndTrashEraseSyncBidirectionallyWithAgent() = runTest {
        var revision = 1
        val remoteNotes = mutableListOf<String>()
        val remoteTrash = mutableListOf<Pair<String, String>>()
        val probe = FakeNotesBrokerProbe(connected = true) { frame ->
            val body = frame.bodyJson.orEmpty()
            when {
                frame.method == "GET" && frame.path == NotesApiRoutes.STATE -> {
                    val notesArr = remoteNotes.joinToString(",") { id ->
                        """{"id":"$id","title":"Remote $id","body":"Body $id","color":"yellow","createdAt":"2026-12-08T18:00:00Z","updatedAt":"2026-12-08T18:00:00Z"}"""
                    }
                    val trashArr = remoteTrash.joinToString(",") { (id, deletedAt) ->
                        """{"note":{"id":"$id","title":"Remote $id","body":"Body $id","color":"yellow","createdAt":"2026-12-08T18:00:00Z","updatedAt":"2026-12-08T18:00:00Z"},"deletedAt":"$deletedAt"}"""
                    }
                    BrokerResponseFrame(frame.callId, 200, """{"success":true,"data":{"notes":[$notesArr],"revision":$revision,"trash":[$trashArr]}}""")
                }
                frame.method == "POST" && frame.path == NotesApiRoutes.INTERACT && body.contains("\"create-note\"") -> {
                    revision += 1
                    val assignedId = "canon-note-42"
                    remoteNotes.add(0, assignedId)
                    val noteJson = """{"id":"$assignedId","title":"Packing List","body":"Passport","color":"yellow","format":{"kind":"text","data":{"pinned":false,"tint":"DEFAULT"}},"createdAt":"2026-12-08T18:00:00Z","updatedAt":"2026-12-08T18:00:00Z"}"""
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        committed(stateOf(revision, noteJson), noteJson),
                    )
                }
                frame.method == "POST" && frame.path == NotesApiRoutes.INTERACT && body.contains("\"update-note\"") -> {
                    revision += 1
                    val noteJson = """{"id":"canon-note-42","title":"Packing List","body":"Passport and charger","color":"slate","format":{"kind":"text","data":{"pinned":true,"tint":"MIST"}},"createdAt":"2026-12-08T18:00:00Z","updatedAt":"2026-12-08T18:01:00Z"}"""
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        committed(stateOf(revision, noteJson), noteJson),
                    )
                }
                frame.method == "POST" && frame.path == NotesApiRoutes.INTERACT && body.contains("\"delete-note\"") -> {
                    revision += 1
                    remoteNotes.remove("canon-note-42")
                    remoteTrash.add("canon-note-42" to "2026-12-08T18:02:00Z")
                    val noteJson = """{"id":"canon-note-42","title":"Packing List","body":"Passport and charger","color":"slate","createdAt":"2026-12-08T18:00:00Z","updatedAt":"2026-12-08T18:01:00Z"}"""
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        committed(stateOf(revision, "", noteJson), noteJson),
                    )
                }
                frame.method == "POST" && frame.path == NotesApiRoutes.INTERACT && body.contains("\"restore-note\"") -> {
                    val expectedEntry = remoteTrash.firstOrNull { it.first == "canon-note-42" }
                    if (expectedEntry == null || !body.contains("\"deletedAt\":\"${expectedEntry.second}\"")) {
                        BrokerResponseFrame(frame.callId, 400, """{"error":"missing_or_mismatched_deletedAt"}""")
                    } else {
                        revision += 1
                        remoteTrash.clear()
                        remoteNotes.add(0, "canon-note-42")
                        val noteJson = """{"id":"canon-note-42","title":"Packing List","body":"Passport and charger","color":"slate","createdAt":"2026-12-08T18:00:00Z","updatedAt":"2026-12-08T18:01:00Z"}"""
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            committed(stateOf(revision, noteJson), noteJson),
                        )
                    }
                }
                frame.method == "POST" && frame.path == NotesApiRoutes.TRASH_ERASE -> {
                    revision += 1
                    remoteTrash.clear()
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"success":true,"data":{"erased":1,"recordingCleanup":[],"state":{"notes":[],"revision":$revision,"trash":[]}}}""",
                    )
                }
                else -> BrokerResponseFrame(frame.callId, 400, """{"error":"bad_request"}""")
            }
        }
        val persistence = InMemoryNotesPersistence()
        val events = mutableListOf<NotesSyncEvent>()
        val store = buildStore(probe, persistence, events)

        val localId = store.createNote(initialTitle = "Packing List", initialBody = "Passport", openInEditor = true)
        val originalVisit = requireNotNull(store.uiState.value.editor).visit
        assertTrue(store.pushUpsert(localId))
        assertEquals("canon-note-42", store.uiState.value.editingNoteId)
        assertTrue(store.uiState.value.editor?.visit === originalVisit)
        assertEquals(listOf("canon-note-42"), persistence.loadAll().map { it.id })

        store.updateNoteBody("canon-note-42", "Passport and charger")
        store.togglePin("canon-note-42")
        store.setNoteTint("canon-note-42", NoteTint.MIST)
        assertTrue(store.pushUpsert("canon-note-42"))
        val updatedReq = probe.requests.last { it.bodyJson.orEmpty().contains("\"update-note\"") }
        assertTrue(updatedReq.bodyJson.orEmpty().contains("\"expectedRevision\":2"))
        assertTrue(store.uiState.value.notes.single().isPinned)
        assertEquals(NoteTint.MIST, store.uiState.value.notes.single().tint)

        store.deleteNote("canon-note-42")
        assertTrue(store.pushDelete("canon-note-42"))
        assertTrue(store.uiState.value.notes.isEmpty())
        assertEquals(1, store.uiState.value.trashedNotes.size)

        store.undoDelete()
        val restoreEvent = events.last() as NotesSyncEvent.Restore
        assertEquals("canon-note-42", restoreEvent.noteId)
        assertEquals("2026-12-08T18:02:00Z", restoreEvent.deletedAtIso)
        assertTrue(store.pushRestore(restoreEvent.noteId, restoreEvent.deletedAtIso))
        assertEquals(1, store.uiState.value.notes.size)
        assertTrue(store.uiState.value.trashedNotes.isEmpty())

        store.deleteNote("canon-note-42")
        assertTrue(store.pushDelete("canon-note-42"))
        assertEquals(1, store.uiState.value.trashedNotes.size)
        assertTrue(store.restoreTrashedNote("canon-note-42", "2026-12-08T18:02:00Z"))
        assertEquals(1, store.uiState.value.notes.size)
        assertTrue(store.uiState.value.trashedNotes.isEmpty())

        store.deleteNote("canon-note-42")
        assertTrue(store.pushDelete("canon-note-42"))
        assertTrue(store.eraseTrashedNote("canon-note-42", "2026-12-08T18:02:00Z"))
        assertTrue(store.uiState.value.trashedNotes.isEmpty())
    }

    @Test
    fun clearingSyncedNoteIsAnEditAndOnlyExplicitDeleteMovesItToTrashWhileFastUndoSkipsStaleDelete() = runTest {
        var revision = 2
        val remoteNotes = linkedMapOf(
            "synced-clear" to ("Temp" to "Body"),
            "synced-undo" to ("Keep" to "Alive"),
        )
        var deleteRequests = 0
        val probe = FakeNotesBrokerProbe(connected = true) { frame ->
            val body = frame.bodyJson.orEmpty()
            fun snapJson(deleted: String = "") = stateOf(revision, remoteNotes.entries.joinToString(",") { (id, pair) ->
                noteRow(id, pair.first, pair.second)
            }, deleted)
            when {
                frame.method == "GET" && frame.path == NotesApiRoutes.STATE ->
                    BrokerResponseFrame(frame.callId, 200, """{"success":true,"data":${snapJson()}}""")
                frame.method == "POST" && frame.path == NotesApiRoutes.INTERACT && body.contains("\"update-note\"") -> {
                    assertTrue(body.contains("\"id\":\"synced-clear\""))
                    assertTrue(body.contains("\"content\":\"Untitled\""))
                    remoteNotes["synced-clear"] = "Untitled" to ""
                    revision += 1
                    BrokerResponseFrame(frame.callId, 200, committed(snapJson(), noteRow("synced-clear", "Untitled", "")))
                }
                frame.method == "POST" && frame.path == NotesApiRoutes.INTERACT && body.contains("\"delete-note\"") -> {
                    deleteRequests += 1
                    val id = Regex("\"id\":\"([^\"]+)\"").find(body)!!.groupValues[1]
                    val (title, text) = requireNotNull(remoteNotes.remove(id))
                    val deleted = noteRow(id, title, text)
                    revision += 1
                    BrokerResponseFrame(frame.callId, 200, committed(snapJson(deleted), deleted))
                }
                else -> BrokerResponseFrame(frame.callId, 404, "{}")
            }
        }
        val events = mutableListOf<NotesSyncEvent>()
        val store = buildStore(probe, events = events)
        assertTrue(store.syncWithAgent())

        store.openNote("synced-clear")
        store.updateNoteTitle("synced-clear", "")
        store.updateNoteBody("synced-clear", "")
        store.closeEditor()
        assertTrue(events.none { it is NotesSyncEvent.Delete })
        assertEquals(NotesSyncEvent.Upsert("synced-clear", immediate = true), events.last())
        assertTrue(store.pushUpsert("synced-clear"))
        assertEquals(0, deleteRequests)
        assertEquals("Untitled" to "", remoteNotes["synced-clear"])
        assertTrue(store.uiState.value.trashedNotes.isEmpty())
        store.deleteNote("synced-clear")
        val delEvent = events.last() as NotesSyncEvent.Delete
        assertEquals("synced-clear", delEvent.noteId)
        assertTrue(store.pushDelete(delEvent.noteId))
        assertTrue(store.syncWithAgent())
        assertEquals(listOf("synced-undo"), store.uiState.value.notes.map { it.id })
        assertEquals(1, deleteRequests)

        store.deleteNote("synced-undo")
        store.undoDelete()
        assertTrue(store.pushDelete("synced-undo"))
        assertTrue(store.pushRestore("synced-undo"))
        assertEquals(1, deleteRequests)
        assertEquals(listOf("synced-undo"), store.uiState.value.notes.map { it.id })
    }

    @Test
    fun conflict409OnUpdateRefreshesRevisionAndRetriesOnce() = runTest {
        var updateCalls = 0
        val probe = FakeNotesBrokerProbe(connected = true) { frame ->
            val body = frame.bodyJson.orEmpty()
            when {
                frame.method == "GET" && frame.path == NotesApiRoutes.STATE -> {
                    val rev = if (updateCalls == 0) 2 else 7
                    val noteJson = """{"id":"n-1","title":"Draft","body":"Old","color":"yellow","createdAt":"2026-12-08T18:00:00Z","updatedAt":"2026-12-08T18:00:00Z"}"""
                    BrokerResponseFrame(frame.callId, 200, """{"success":true,"data":{"notes":[$noteJson],"revision":$rev,"trash":[]}}""")
                }
                frame.method == "POST" && frame.path == NotesApiRoutes.INTERACT && body.contains("\"update-note\"") -> {
                    updateCalls += 1
                    if (updateCalls == 1) {
                        BrokerResponseFrame(frame.callId, 409, """{"error":"conflict"}""")
                    } else {
                        assertTrue(body.contains("\"expectedRevision\":7"))
                        val noteJson = """{"id":"n-1","title":"Draft","body":"Updated after retry","color":"yellow","createdAt":"2026-12-08T18:00:00Z","updatedAt":"2026-12-08T18:05:00Z"}"""
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            committed(stateOf(8, noteJson), noteJson),
                        )
                    }
                }
                else -> BrokerResponseFrame(frame.callId, 404, "{}")
            }
        }
        val store = buildStore(probe)
        assertTrue(store.syncWithAgent())

        store.updateNoteBody("n-1", "Updated after retry")
        assertTrue(store.pushUpsert("n-1"))
        assertEquals(2, updateCalls)
        assertEquals("Updated after retry", store.uiState.value.notes.single().body)
    }

    @Test
    fun offlineCreatedNoteAndOfflineDeletionReconcileOnReconnect() = runTest {
        val remoteNotes = linkedMapOf(
            "remote-keep" to ("Keep Me" to "Still here"),
            "remote-del" to ("Delete Offline" to "Will be deleted"),
        )
        var revision = 3
        val probe = FakeNotesBrokerProbe(connected = true) { frame ->
            val body = frame.bodyJson.orEmpty()
            fun snapshotJson(deleted: String = "") = stateOf(revision, remoteNotes.entries.joinToString(",") { (id, pair) ->
                noteRow(id, pair.first, pair.second)
            }, deleted)
            when {
                frame.method == "GET" && frame.path == NotesApiRoutes.STATE ->
                    BrokerResponseFrame(frame.callId, 200, """{"success":true,"data":${snapshotJson()}}""")
                frame.method == "POST" && frame.path == NotesApiRoutes.INTERACT && body.contains("\"delete-note\"") -> {
                    revision += 1
                    val (title, text) = requireNotNull(remoteNotes.remove("remote-del"))
                    val deleted = noteRow("remote-del", title, text)
                    BrokerResponseFrame(frame.callId, 200, committed(snapshotJson(deleted), deleted))
                }
                frame.method == "POST" && frame.path == NotesApiRoutes.INTERACT && body.contains("\"create-note\"") -> {
                    revision += 1
                    remoteNotes["remote-offline-1"] = "Offline Idea" to "Captured on airplane"
                    val made = noteRow("remote-offline-1", "Offline Idea", "Captured on airplane")
                    BrokerResponseFrame(frame.callId, 200, committed(snapshotJson(), made))
                }
                else -> BrokerResponseFrame(frame.callId, 404, "{}")
            }
        }
        val persistence = InMemoryNotesPersistence()
        val store = buildStore(probe, persistence)
        assertTrue(store.syncWithAgent())
        assertEquals(2, store.uiState.value.notes.size)

        probe.connected = false
        assertFalse(store.syncWithAgent())
        store.deleteNote("remote-del")
        val localOfflineId = store.createNote(initialTitle = "Offline Idea", initialBody = "Captured on airplane", openInEditor = false)
        assertNotNull(store.uiState.value.notes.firstOrNull { it.id == localOfflineId })

        val restartedStore = buildStore(probe, persistence)
        probe.connected = true
        assertTrue(restartedStore.syncWithAgent())

        val finalIds = restartedStore.uiState.value.notes.map { it.id }.toSet()
        assertEquals(setOf("remote-keep", "remote-offline-1"), finalIds)
        assertFalse("remote-del" in remoteNotes)
        assertTrue("remote-offline-1" in remoteNotes)
    }

    private suspend fun requestNote(store: NotesStore, path: String): Boolean {
        val verified = VerifiedAgentOpen(
            uri = "alpha://notes/$path",
            claimId = "fixture",
            ticket = 1,
            nonce = "synthetic",
            payload = null,
        )
        return NotesAgentOpenHandler.apply(store, verified, brokerWaitTimeoutMs = 0)
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun accountCacheWaitsForFreshFormatAndLinksStayOwnerOnlyAcrossAllAgentEntrypoints() = runTest {
        val link = noteRow("clip-1", "Travel", "", ""","format":{"kind":"link","data":{"url":"https://example.org"}}""")
        val plain = noteRow("text-2", "Letters", "Body")
        val state = stateOf(6, "$link,$plain")
        val probe = FakeNotesBrokerProbe { frame ->
            BrokerResponseFrame(frame.callId, 200, """{"success":true,"data":$state}""")
        }
        val disk = InMemoryNotesPersistence()
        assertTrue(buildStore(probe, disk).syncWithAgent())
        val store = buildStore(probe, disk)
        val frames = NotesScreenFrames()
        val actions = ScreenActions<Any, NotesScreenFrame>(store::notesScreenSurface)
        val assistant = Any()
        fun offer(vararg controls: NotesScreenControl) =
            actions.offer(assistant, frames.capture(store.uiState.value, controls.toSet()))
        val cached = store.uiState.value.notes.first()
        assertEquals(NoteSourceKind.UNVERIFIED, cached.sourceKind)
        assertNull(offer(NotesScreenControl.SavedCard(cached, 1)))
        probe.connected = false
        assertFalse(requestNote(store, "note/text-2"))
        assertNull(store.uiState.value.editor)
        probe.connected = true
        assertFalse(requestNote(store, "note/clip-1"))
        assertFalse(requestNote(store, "open?title=Travel"))
        assertFalse(requestNote(store, "move?id=clip-1"))
        val clip = store.uiState.value.notes.single { it.id == "clip-1" }
        assertEquals(NoteSourceKind.LINK, clip.sourceKind)
        assertNull(store.openSavedNoteFromScreen(store.uiState.value, clip))
        assertNull(offer(NotesScreenControl.SavedCard(clip, 1)))
        store.openNote(clip.id)
        assertEquals("https://example.org", store.uiState.value.editingNote?.body)
        val context = NotesContextBuilder.fromState(store.uiState.value)
        assertTrue(context.sensitive)
        assertNull(context.focusedEntityId)
        assertTrue(listOf(clip.id, clip.title, clip.body).none(context.toBoundedSnapshotJson()::contains))
        assertNull(offer(NotesScreenControl.TITLE, NotesScreenControl.BODY, NotesScreenControl.BACK))
        val moving = requireNotNull(store.showMoveSheet(clip.id)?.moveSheet)
        frames.listCoverChanged(moving, true)
        assertTrue(NotesContextBuilder.fromState(store.uiState.value).sensitive)
        assertNull(offer(NotesScreenControl.CLOSE_MOVE, NotesScreenControl.TITLE))
        store.showMoveSheet(null)
        frames.listCoverChanged(moving, false)
        store.addToChecklist(clip.id)
        store.addChecklistItem(clip.id, "item")
        assertEquals(clip, store.uiState.value.editingNote)
        assertTrue(store.pendingDirtyNoteIds().isEmpty())
        store.closeEditor()
        assertTrue(requestNote(store, "note/text-2"))
        assertEquals("text-2", store.uiState.value.editingNoteId)
        assertTrue(probe.requests.none { it.method == "POST" })
    }

    @Test
    fun duplicateTitlesAndIncorrectIdsCannotRedirectAnAgentOpenMoveOrRestore() = runTest {
        val active = listOf("work-1", "work-2").joinToString(",") { noteRow(it, "Plan", "Draft") }
        val trash = listOf("old-1", "old-2").joinToString(",") {
            """{"note":${noteRow(it, "Draft", "Old")},"deletedAt":"2026-12-08T18:02:00Z"}"""
        }
        val state = """{"revision":10,"notes":[$active],"trash":[$trash]}"""
        val probe = FakeNotesBrokerProbe { frame ->
            BrokerResponseFrame(frame.callId, 200, """{"success":true,"data":$state}""")
        }
        val store = buildStore(probe)
        assertTrue(store.syncWithAgent())
        requireNotNull(store.createFolder("Work"))
        for (path in listOf(
            "open?title=plan", "move?title=Plan&folder=Work", "restore?title=Draft",
            "note/Plan", "open?id=wrong&title=Plan", "restore?id=Draft",
        )) assertFalse(path, requestNote(store, path))
        assertNull(store.uiState.value.editor)
        assertTrue(store.uiState.value.notes.all { it.folderId == null })
        assertTrue(probe.requests.none { it.method == "POST" })
        assertTrue(requestNote(store, "note/work-2"))
        assertEquals("work-2", store.uiState.value.editingNoteId)
    }

    @Test
    fun savedVoiceSourceCannotBeReplacedWithAChecklistByTheOwnerOrAssistant() = runTest {
        val voice = noteRow("audio-1", "Talk", "", ""","format":{"kind":"voice","data":{"lines":[{"t":"Quote"}]}}""")
        val probe = FakeNotesBrokerProbe { frame ->
            BrokerResponseFrame(frame.callId, 200, """{"success":true,"data":${stateOf(7, voice)}}""")
        }
        val store = buildStore(probe)
        assertTrue(store.syncWithAgent())
        assertTrue(requestNote(store, "note/audio-1"))
        val note = requireNotNull(store.uiState.value.editingNote)
        val actions = ScreenActions<Any, NotesScreenFrame>(store::notesScreenSurface)
        val frame = NotesScreenFrames().capture(store.uiState.value, setOf(NotesScreenControl.CHECKLIST))
        assertNull(actions.offer(Any(), frame))
        store.addToChecklist(note.id)
        assertEquals(note, store.uiState.value.editingNote)
        assertEquals("Quote", note.body)
        assertTrue(store.pendingDirtyNoteIds().isEmpty())
    }

    @Test
    fun coldLaunchExplicitNoteOpenAwaitsBinderSyncsOnceAndOpensAgentCreatedNote() = runTest {
        val stateGate = CompletableDeferred<Unit>()
        val probe = FakeNotesBrokerProbe(connected = false) { frame ->
            when {
                frame.method == "GET" && frame.path == NotesApiRoutes.STATE -> {
                    stateGate.await()
                    BrokerResponseFrame(
                        callId = frame.callId,
                        status = 200,
                        bodyJson = """{"success":true,"data":{"notes":[{"id":"taco-night-1","title":"Taco Night","body":"Bring limes and salsa","color":"yellow","createdAt":"2026-12-09T10:00:00Z","updatedAt":"2026-12-09T10:00:00Z"}],"revision":2,"trash":[]}}""",
                    )
                }
                else -> BrokerResponseFrame(frame.callId, 404, """{"error":"not_found"}""")
            }
        }
        val transport = ResilientAlphaAgentTransport(probe = probe)
        transport.connect()
        val store = NotesStore(
            transport = transport,
            persistence = InMemoryNotesPersistence(),
            agentClient = NotesAgentClient(probe = probe, nowEpochSecProvider = { 1_765_240_000L }),
        )

        val replies = mutableListOf<Triple<Boolean, String?, String?>>()
        val verified = VerifiedAgentOpen(
            uri = "alpha://notes/note/taco-night-1",
            claimId = "claim-taco-1",
            ticket = 1,
            nonce = "n-taco",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, resultJson, err ->
                replies += Triple(switched, resultJson, err)
            },
        )

        val openJob = async { NotesAgentOpenHandler.apply(store, verified) }
        val connectJob = launch {
            delay(50L)
            probe.simulateConnected()
            val collectorSync = launch { store.syncWithAgent() }
            delay(50L)
            stateGate.complete(Unit)
            collectorSync.join()
        }

        assertTrue(openJob.await())
        connectJob.join()
        assertEquals("taco-night-1", store.uiState.value.editingNoteId)
        assertEquals("Taco Night", store.uiState.value.editingNote?.title)
        assertEquals(1, probe.requests.count { it.method == "GET" && it.path == NotesApiRoutes.STATE })
        assertEquals(1, replies.size)
        assertTrue(replies.single().first)
        assertNull(replies.single().third)
    }

    @Test
    fun coldLaunchExplicitNoteOpenStillMissingAfterSyncRepliesNotFound() = runTest {
        val probe = FakeNotesBrokerProbe(connected = true) { frame ->
            if (frame.method == "GET" && frame.path == NotesApiRoutes.STATE) {
                BrokerResponseFrame(
                    callId = frame.callId,
                    status = 200,
                    bodyJson = """{"success":true,"data":{"notes":[{"id":"other-note","title":"Other","body":"Body","color":"yellow","createdAt":"2026-12-09T10:00:00Z","updatedAt":"2026-12-09T10:00:00Z"}],"revision":1,"trash":[]}}""",
                )
            } else {
                BrokerResponseFrame(frame.callId, 404, """{"error":"not_found"}""")
            }
        }
        val store = buildStore(probe)
        val replies = mutableListOf<Pair<Boolean, String?>>()
        val verified = VerifiedAgentOpen(
            uri = "alpha://notes/note/missing-note-99",
            claimId = "claim-missing",
            ticket = 2,
            nonce = "n-miss",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies += switched to err },
        )

        assertFalse(NotesAgentOpenHandler.apply(store, verified))
        assertNull(store.uiState.value.editingNoteId)
        assertEquals(listOf("other-note"), store.uiState.value.notes.map { it.id })
        assertEquals(1, probe.requests.count { it.method == "GET" && it.path == NotesApiRoutes.STATE })
        assertEquals(listOf(false to "NotFound"), replies)
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun concurrentSyncWithAgentDeduplicatesInFlightBrokerRequests() = runTest {
        val firstGate = CompletableDeferred<Unit>()
        var stateCalls = 0
        var revision = 1
        val probe = FakeNotesBrokerProbe(connected = true) { frame ->
            if (frame.method == "GET" && frame.path == NotesApiRoutes.STATE) {
                stateCalls += 1
                if (stateCalls == 1) {
                    firstGate.await()
                }
                BrokerResponseFrame(
                    callId = frame.callId,
                    status = 200,
                    bodyJson = """{"success":true,"data":{"notes":[{"id":"sync-1","title":"Synced","body":"Ok","color":"yellow","createdAt":"2026-12-09T10:00:00Z","updatedAt":"2026-12-09T10:00:00Z"}],"revision":$revision,"trash":[]}}""",
                )
            } else {
                BrokerResponseFrame(frame.callId, 404, """{"error":"not_found"}""")
            }
        }
        val store = buildStore(probe)

        val assistant = Any()
        val actions = ScreenActions<Any, NotesScreenFrame>(store::notesScreenSurface)
        val menu = CompletableDeferred<NotesScreenFrame?>()
        val frames = NotesScreenFrames { state, control ->
            menu.await()?.let { it.state === state && control in it.visible } == true
        }
        fun list() = frames.capture(store.uiState.value, setOf(NotesScreenControl.LIST_OPTIONS))
        fun options() = requireNotNull(actions.offer(assistant, list())).targets.single().id
        val emptyList = options()
        val d1 = async { store.syncWithAgent() }
        val d2 = async { store.syncWithAgent() }
        val d3 = async { store.syncWithAgent() }
        delay(20L)
        firstGate.complete(Unit)

        assertEquals(listOf(true, true, true), awaitAll(d1, d2, d3))
        assertEquals(1, stateCalls)
        assertEquals(false, actions.perform(assistant, list(), emptyList, ScreenInput.Press))
        val previousRevision = options()
        revision++
        assertTrue(store.syncWithAgent())
        assertEquals(2, stateCalls)
        assertEquals(false, actions.perform(assistant, list(), previousRevision, ScreenInput.Press))
        val beforeFailedRefresh = options()
        revision--
        assertFalse(store.syncWithAgent())
        assertEquals(false, actions.perform(assistant, list(), beforeFailedRefresh, ScreenInput.Press))
        revision++
        assertTrue(store.syncWithAgent())
        val populatedList = options()
        assertTrue(store.syncWithAgent())
        val opening = async(start = CoroutineStart.UNDISPATCHED) {
            actions.perform(assistant, list(), populatedList, ScreenInput.Press)
        }
        frames.listCoverChanged(NotesListMode.OPTIONS, true)
        menu.complete(frames.capture(store.uiState.value, setOf(NotesScreenControl.NEW_FOLDER)))
        assertEquals(true, opening.await())
        assertEquals("New folder", requireNotNull(actions.offer(assistant, menu.await())).targets.single().label)
    }

    @Test
    fun syncPullsAgentNotesMoveIntoFolderBetweenFoldersAndOutOfFolder() = runTest {
        var remoteFolderField = ""
        var revision = 1
        val probe = FakeNotesBrokerProbe(connected = true) { frame ->
            if (frame.method == "GET" && frame.path == NotesApiRoutes.STATE) {
                val noteJson = """{"id":"move-note-1","title":"Test Note","body":"Keep this body intact","color":"yellow","format":{"kind":"text","data":{"pinned":false,"tint":"DEFAULT"$remoteFolderField}},"createdAt":"2026-12-09T10:00:00Z","updatedAt":"2026-12-09T10:05:00Z"}"""
                BrokerResponseFrame(
                    callId = frame.callId,
                    status = 200,
                    bodyJson = """{"success":true,"data":{"notes":[$noteJson],"revision":$revision,"trash":[]}}""",
                )
            } else {
                BrokerResponseFrame(frame.callId, 404, "{}")
            }
        }
        val persistence = InMemoryNotesPersistence()
        val store = buildStore(probe, persistence)
        val mainFolder = requireNotNull(store.createFolder("main notes folder"))
        val archiveFolder = requireNotNull(store.createFolder("Archive"))

        assertTrue(store.syncWithAgent())
        assertNull(store.uiState.value.notes.single().folderId)

        revision = 2
        remoteFolderField = ""","folderId":"${mainFolder.id}""""
        assertTrue(store.syncWithAgent())
        assertEquals(mainFolder.id, store.uiState.value.notes.single().folderId)
        assertEquals(mainFolder.id, persistence.loadAll().single().folderId)
        assertEquals(listOf("move-note-1"), NotesOrganizer.filterAndPartition(store.uiState.value.notes, "", mainFolder.id).others.map { it.id })

        revision = 3
        remoteFolderField = ""","folderId":"${archiveFolder.id}""""
        assertTrue(store.syncWithAgent())
        assertEquals(archiveFolder.id, store.uiState.value.notes.single().folderId)
        assertTrue(NotesOrganizer.filterAndPartition(store.uiState.value.notes, "", mainFolder.id).others.isEmpty())
        assertEquals(listOf("move-note-1"), NotesOrganizer.filterAndPartition(store.uiState.value.notes, "", archiveFolder.id).others.map { it.id })

        revision = 4
        remoteFolderField = ""","folderId":null"""
        assertTrue(store.syncWithAgent())
        assertNull(store.uiState.value.notes.single().folderId)
        assertNull(persistence.loadAll().single().folderId)

        revision = 5
        remoteFolderField = ""","folderId":"${mainFolder.id}""""
        assertTrue(store.syncWithAgent())
        assertEquals(mainFolder.id, store.uiState.value.notes.single().folderId)

        revision = 6
        remoteFolderField = ""
        assertTrue(store.syncWithAgent())
        assertNull(store.uiState.value.notes.single().folderId)
        assertEquals("Keep this body intact", store.uiState.value.notes.single().body)
    }

    @Test
    fun localMoveToFolderAndCreateInFolderPushFolderIdAndReconcileOfflineMoves() = runTest {
        var revision = 2
        val remoteFolderById = linkedMapOf<String, String?>("canon-1" to null)
        var updateAttempts = 0
        val probe = FakeNotesBrokerProbe(connected = true) { frame ->
            val body = frame.bodyJson.orEmpty()
            fun row(id: String): String {
                val folder = remoteFolderById[id]?.let { ""","folderId":"$it"""" }.orEmpty()
                val fields = ""","format":{"kind":"text","data":{"pinned":false,"tint":"DEFAULT"$folder}}"""
                return if (id == "canon-2") noteRow(id, "Trip Plan", "Book train", fields)
                else noteRow(id, "Note $id", "Body $id", fields)
            }
            fun snapJson() = stateOf(revision, remoteFolderById.keys.joinToString(",", transform = ::row))
            when {
                frame.method == "GET" && frame.path == NotesApiRoutes.STATE ->
                    BrokerResponseFrame(frame.callId, 200, """{"success":true,"data":${snapJson()}}""")
                frame.method == "POST" && frame.path == NotesApiRoutes.INTERACT && body.contains("\"update-note\"") -> {
                    updateAttempts += 1
                    if (updateAttempts == 1) {
                        revision = 5
                        BrokerResponseFrame(frame.callId, 409, """{"error":"conflict"}""")
                    } else {
                        val id = Regex("\"id\":\"([^\"]+)\"").find(body)!!.groupValues[1]
                        val folderMatch = Regex("\"folderId\":\"([^\"]+)\"").find(body)
                        remoteFolderById[id] = folderMatch?.groupValues?.get(1)
                        revision += 1
                        BrokerResponseFrame(frame.callId, 200, committed(snapJson(), row(id)))
                    }
                }
                frame.method == "POST" && frame.path == NotesApiRoutes.INTERACT && body.contains("\"create-note\"") -> {
                    val folderMatch = Regex("\"folderId\":\"([^\"]+)\"").find(body)
                    val fid = folderMatch?.groupValues?.get(1)
                    remoteFolderById["canon-2"] = fid
                    revision += 1
                    BrokerResponseFrame(frame.callId, 200, committed(snapJson(), row("canon-2")))
                }
                else -> BrokerResponseFrame(frame.callId, 404, "{}")
            }
        }
        val persistence = InMemoryNotesPersistence()
        val events = mutableListOf<NotesSyncEvent>()
        val store = buildStore(probe, persistence, events)
        val trips = requireNotNull(store.createFolder("Trips"))
        assertTrue(store.syncWithAgent())

        assertTrue(store.moveNoteToFolder("canon-1", trips.id))
        val moveEvent = events.last() as NotesSyncEvent.Upsert
        assertEquals("canon-1", moveEvent.noteId)
        assertTrue(moveEvent.immediate)
        assertTrue(store.pushUpsert("canon-1"))
        assertEquals(2, updateAttempts)
        assertEquals(trips.id, remoteFolderById["canon-1"])
        assertEquals(trips.id, store.uiState.value.notes.first { it.id == "canon-1" }.folderId)

        store.selectFolder(trips.id)
        val localCreated = store.createNote(initialTitle = "Trip Plan", initialBody = "Book train", openInEditor = false)
        assertTrue(store.pushUpsert(localCreated))
        assertEquals(trips.id, remoteFolderById["canon-2"])
        val createReq = probe.requests.last { it.bodyJson.orEmpty().contains("\"create-note\"") }
        assertTrue(createReq.bodyJson.orEmpty().contains(""""folderId":"${trips.id}""""))

        probe.connected = false
        assertTrue(store.moveNoteToFolder("canon-1", null))
        assertNull(store.uiState.value.notes.first { it.id == "canon-1" }.folderId)

        val relaunched = buildStore(probe, persistence)
        probe.connected = true
        assertTrue(relaunched.syncWithAgent())
        assertNull(remoteFolderById["canon-1"])
        assertNull(relaunched.uiState.value.notes.first { it.id == "canon-1" }.folderId)
        assertEquals(trips.id, relaunched.uiState.value.notes.first { it.id == "canon-2" }.folderId)
    }

    @Test
    fun syncAutoDiscoversUnknownRemoteFolderAndDoesNotResurrectLocallyDeletedFolder() = runTest {
        var revision = 1
        val remoteNotes = linkedMapOf<String, Pair<String?, String?>>(
            "n-1" to ("f-reading-list" to "Reading List"),
            "n-2" to ("f-receipts" to null),
        )
        val probe = FakeNotesBrokerProbe(connected = true) { frame ->
            val body = frame.bodyJson.orEmpty()
            fun row(id: String): String {
                val (folder, name) = remoteNotes.getValue(id)
                val fields = buildString {
                    if (folder != null) append(""","folderId":"$folder"""")
                    if (name != null) append(""","folderName":"$name"""")
                }
                return noteRow(id, "Title $id", "Body $id", ""","format":{"kind":"text","data":{"pinned":false,"tint":"DEFAULT"$fields}}""")
            }
            fun snapJson() = stateOf(revision, remoteNotes.keys.joinToString(",", transform = ::row))
            when {
                frame.method == "GET" && frame.path == NotesApiRoutes.STATE ->
                    BrokerResponseFrame(frame.callId, 200, """{"success":true,"data":${snapJson()}}""")
                frame.method == "POST" && frame.path == NotesApiRoutes.INTERACT && body.contains("\"update-note\"") -> {
                    val id = Regex("\"id\":\"([^\"]+)\"").find(body)!!.groupValues[1]
                    val fid = Regex("\"folderId\":\"([^\"]+)\"").find(body)?.groupValues?.get(1)
                    remoteNotes[id] = fid to null
                    revision += 1
                    BrokerResponseFrame(frame.callId, 200, committed(snapJson(), row(id)))
                }
                else -> BrokerResponseFrame(frame.callId, 404, "{}")
            }
        }
        val persistence = InMemoryNotesPersistence()
        val events = mutableListOf<NotesSyncEvent>()
        val store = buildStore(probe, persistence, events)

        assertTrue(store.syncWithAgent())
        val foldersById = store.uiState.value.folders.associateBy { it.id }
        assertEquals("Reading List", foldersById["f-reading-list"]?.name)
        assertEquals("Receipts", foldersById["f-receipts"]?.name)
        assertEquals(2, persistence.loadFolders().size)

        assertTrue(store.deleteFolder("f-receipts"))
        assertTrue(events.any { it is NotesSyncEvent.Upsert && it.noteId == "n-2" && it.immediate })
        assertTrue(store.pushUpsert("n-2"))
        assertNull(remoteNotes["n-2"]?.first)

        remoteNotes["n-2"] = "f-receipts" to "Receipts"
        revision += 1
        assertTrue(store.syncWithAgent())
        assertFalse(store.uiState.value.folders.any { it.id == "f-receipts" })
        assertNull(store.uiState.value.notes.first { it.id == "n-2" }.folderId)

        val restarted = buildStore(probe, persistence)
        assertTrue(restarted.syncWithAgent())
        assertFalse(restarted.uiState.value.folders.any { it.id == "f-receipts" })
        assertNull(restarted.uiState.value.notes.first { it.id == "n-2" }.folderId)
    }

    @Test
    fun agentOpenMoveAndRestoreResolveRemoteNotesAndTrashByTitleOnColdStart() = runTest {
        var revision = 1
        var trashed = true
        var stateFetches = 0
        val probe = FakeNotesBrokerProbe(connected = true) { frame ->
            val body = frame.bodyJson.orEmpty()
            val activeNotes = buildList {
                add("""{"id":"remote-42","title":"Trip Packing","body":"Charger","color":"yellow","format":{"kind":"text","data":{"pinned":false,"tint":"DEFAULT"}},"createdAt":"2026-12-09T10:00:00Z","updatedAt":"2026-12-09T10:00:00Z"}""")
                if (!trashed) {
                    add("""{"id":"trash-9","title":"Old Draft","body":"Keep","color":"yellow","format":{"kind":"text","data":{"pinned":false,"tint":"DEFAULT"}},"createdAt":"2026-12-09T09:00:00Z","updatedAt":"2026-12-09T09:00:00Z"}""")
                }
            }.joinToString(",")
            val trashJson = if (trashed) {
                """[{"note":{"id":"trash-9","title":"Old Draft","body":"Keep","color":"yellow","format":{"kind":"text","data":{"pinned":false,"tint":"DEFAULT"}},"createdAt":"2026-12-09T09:00:00Z","updatedAt":"2026-12-09T09:00:00Z"},"deletedAt":"2026-12-09T09:30:00Z"}]"""
            } else {
                "[]"
            }
            when {
                frame.method == "GET" && frame.path == NotesApiRoutes.STATE -> {
                    stateFetches += 1
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"success":true,"data":{"notes":[$activeNotes],"revision":$revision,"trash":$trashJson}}""",
                    )
                }
                frame.method == "POST" && frame.path == NotesApiRoutes.INTERACT && body.contains("\"restore-note\"") -> {
                    trashed = false
                    revision += 1
                    val restored = noteRow("trash-9", "Old Draft", "Keep")
                    val active = noteRow("remote-42", "Trip Packing", "Charger") + "," + restored
                    BrokerResponseFrame(frame.callId, 200, committed(stateOf(revision, active), restored))
                }
                else -> BrokerResponseFrame(frame.callId, 404, "{}")
            }
        }
        val store = buildStore(probe)
        val travel = requireNotNull(store.createFolder("Travel"))

        val coldMove = VerifiedAgentOpen(
            uri = "alpha://notes/move?title=Trip%20Packing&folder=Travel",
            claimId = "cold-mv-1",
            ticket = 1,
            nonce = "nmv-1",
            payload = null,
        )
        assertTrue(NotesAgentOpenHandler.apply(store, coldMove))
        assertEquals(travel.id, store.uiState.value.notes.first { it.id == "remote-42" }.folderId)

        val fetchesBeforeLocalTitleOpen = stateFetches
        val localTitleOpen = VerifiedAgentOpen(
            uri = "alpha://notes/open?title=Trip%20Packing",
            claimId = "local-open-1",
            ticket = 2,
            nonce = "nlo-1",
            payload = null,
        )
        assertTrue(NotesAgentOpenHandler.apply(store, localTitleOpen))
        assertEquals("remote-42", store.uiState.value.editingNoteId)
        assertEquals(fetchesBeforeLocalTitleOpen, stateFetches)

        val coldRestoreStore = buildStore(probe)
        val coldRestore = VerifiedAgentOpen(
            uri = "alpha://notes/restore?title=Old%20Draft",
            claimId = "cold-rs-1",
            ticket = 3,
            nonce = "nrs-1",
            payload = null,
        )
        assertTrue(NotesAgentOpenHandler.apply(coldRestoreStore, coldRestore))
        assertTrue(coldRestoreStore.uiState.value.notes.any { it.id == "trash-9" })
    }
}

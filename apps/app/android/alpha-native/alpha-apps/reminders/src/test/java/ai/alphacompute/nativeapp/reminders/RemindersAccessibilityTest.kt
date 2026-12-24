package ai.alphacompute.nativeapp.reminders

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.ViewModelProvider
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class RemindersAccessibilityTest {
    private val actions = mutableListOf<String>()
    private val updates = mutableListOf<ReminderEditorDraft>()
    private val listUpdates = mutableListOf<ReminderListDraft>()
    private val today = "2026-12-13"

    @After
    fun finishFrames() = shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)

    // spec/app/reminders/index.md, "Undo within five seconds restores a hidden deletion or reverts the completed reminder's exact prior state"
    @Test
    fun completionOffersAndUncertainOutcomesHaveDistinctActions() {
        val hold = CompletionOffer("first", System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime())
        screen(RemindersUiState(completionOffer = hold)) { nodes ->
            nodes.single { it.label() == "Undo" }.press()
            assertEquals(listOf("undo"), actions)
        }
        screen(RemindersUiState(completionProblem = "Undo unconfirmed.")) { nodes ->
            assertTrue(nodes.none { it.label() == "Undo" })
            assertTrue(nodes.any { it.label() == "Dismiss" })
        }
    }

    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }
    private fun SemanticsNode.label() = config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text
    private fun SemanticsNode.press() = assertTrue(config[SemanticsActions.OnClick].action!!.invoke())

    private fun View.composeRoot(): ViewRootForTest? {
        if (this is ViewRootForTest) return this
        if (this is ViewGroup) {
            for (index in 0 until childCount) getChildAt(index).composeRoot()?.let { return it }
        }
        return null
    }

    private fun screen(
        state: RemindersUiState,
        largeRtl: Boolean = false,
        check: (List<SemanticsNode>) -> Unit,
    ) {
        if (largeRtl) RuntimeEnvironment.setFontScale(2f)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            var listWindow: View? = null
            controller.get().setContentView(view)
            val content: @Composable () -> Unit = {
                RemindersScreen(
                    editorToday = today, zone = ZoneId.systemDefault(), uiState = state,
                    onOpenSmartView = {}, onOpenCustomList = {}, onNavigateToOverview = {},
                    onSetSortMenuOpen = {}, onSetSortKey = {}, onToggleShowCompleted = {},
                    onSetPriorityFilter = {}, onSearchChange = {}, onQuickTitleChange = {},
                    onQuickPresetChange = { actions.add(it?.name?.lowercase() ?: "default") }, onQuickAddSubmit = {}, onOpenNewEditor = {},
                    onOpenEditEditor = { actions.add("open $it") },
                    onUpdateDraft = { updates.add(it(requireNotNull(state.editorDraft))) },
                    onSetEditorPage = {}, onSaveDraft = {}, onCloseEditor = {},
                    onToggleComplete = { actions.add("complete $it") },
                    onSnooze = { _, _ -> }, onToggleFlag = {},
                    onToggleSubtask = { id, sub -> actions.add("toggle $id $sub") },
                    onDelete = {}, onUndoDelete = {}, onDismissUndoDelete = {},
                    onUndoCompletion = { actions += "undo" }, onExpireCompletion = {},
                    onOpenListEditor = {},
                    onUpdateListDraft = { visit, change ->
                        val draft = requireNotNull(state.listDraft)
                        assertEquals(draft.visit, visit)
                        listUpdates.add(change(draft))
                    },
                    onCloseListEditor = {}, onSaveList = {}, onListRendered = { _, window -> listWindow = window },
                    onDeleteList = { _, _ -> }, onClearCompleted = {}, onClearNotice = {},
                    reportControl = { _, _, _ -> }, reportRow = { _, _, _ -> },
                    onEditorViewportPlaced = {}, onCoverChanged = { _, _ -> },
                )
            }
            view.setContent {
                if (largeRtl) CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl, content = content)
                else content()
            }
            view.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 320, 640)
            val window = if (state.listDraft == null) view else {
                shadowOf(Looper.getMainLooper()).idle()
                requireNotNull(listWindow)
            }
            val root = requireNotNull(window.composeRoot())
            val owner = root.semanticsOwner
            if (largeRtl && state.listDraft != null) {
                val scroll = owner.unmergedRootSemanticsNode.walk().single {
                    it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
                }
                val range = scroll.config[SemanticsProperties.VerticalScrollAxisRange]
                val distance = range.maxValue()
                if (distance > 0f) {
                    assertTrue(scroll.config[SemanticsActions.ScrollBy].action!!.invoke(0f, distance))
                    shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
                    Snapshot.sendApplyNotifications()
                    root.measureAndLayoutForTest()
                    assertEquals(distance, range.value(), 0f)
                }
            }
            check((if (largeRtl) owner.unmergedRootSemanticsNode else owner.rootSemanticsNode).walk())
        }
    }

    private fun SemanticsNode.assertTextFits() {
        val results = mutableListOf<TextLayoutResult>()
        assertTrue(config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results))
        val layout = results.single()
        val box = boundsInRoot
        val message = "Label " + label() + " in " + box + " with layout " + layout.size
        assertEquals(2f, layout.layoutInput.density.fontScale, 0f)
        assertEquals(LayoutDirection.Rtl, layout.layoutInput.layoutDirection)
        assertEquals(label(), layout.layoutInput.text.text)
        assertFalse(message, layout.didOverflowHeight)
        assertTrue(message, box.width >= layout.size.width && box.height >= layout.size.height)
        assertEquals(message, layout.layoutInput.text.length, layout.getLineEnd(layout.lineCount - 1))
        for (line in 0 until layout.lineCount) {
            assertFalse(message, layout.isLineEllipsized(line))
            assertTrue(message, layout.getLineLeft(line) >= 0f && layout.getLineRight(line) <= box.width)
            assertTrue(message, layout.getLineTop(line) >= 0f && layout.getLineBottom(line) <= box.height)
        }
    }

    // spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo"
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun longListNameLeavesRoomForItsLabelWithLargeRightToLeftText() {
        val list = ReminderList("l", "A particularly long custom list name for household errands")
        val draft = ReminderEditorDraft(visit = 1, editingItemId = "r", title = "Pack", listId = list.id)
        screen(RemindersUiState(lists = listOf(list), editorDraft = draft), largeRtl = true) { nodes ->
            val label = nodes.single { it.label() == "List" }
            val value = nodes.single { it.label() == list.name }
            label.assertTextFits()
            assertTrue(label.boundsInRoot.width > 0 && value.boundsInRoot.width > 0)
            assertTrue(value.boundsInRoot.right <= label.boundsInRoot.left)
            nodes.single { it.label() == "Edit reminder" }.assertTextFits()
            nodes.single { it.label() == "Save" }.assertTextFits()
            nodes.single { it.label() == "Delete" }.assertTextFits()
        }
    }

    // spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists"
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun listDialogActionsFitTheirLabelsOnACompactScreen() {
        val draft = ReminderListDraft(1, null, "Plans", "green", "star")
        screen(RemindersUiState(listDraft = draft), largeRtl = true) { nodes ->
            nodes.single { it.label() == "Cancel" }.assertTextFits()
            nodes.single { it.label() == "Create list" }.assertTextFits()
        }
    }

    // spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists"
    @Test
    fun listDialogNamesTheSelectedColorAndIconSeparately() {
        val draft = ReminderListDraft(1, null, "Plans", "green", "star")
        screen(RemindersUiState(listDraft = draft)) { nodes ->
            val choices = nodes.filter { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton }
            fun name(node: SemanticsNode) = node.config[SemanticsProperties.ContentDescription].single()
            val selected = choices.filter { it.config[SemanticsProperties.Selected] }
            assertEquals(listOf("Green", "Star"), selected.map(::name).sorted())
            choices.single { name(it) == "Blue" }.press()
            choices.single { name(it) == "Home" }.press()
            assertEquals(listOf(draft.copy(color = "blue"), draft.copy(icon = "home")), listUpdates)
        }
    }

    // spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo"
    @Test
    fun optionRowsAnnounceTheirOwnNamesAndSelection() {
        val draft = ReminderEditorDraft(visit = 1, priority = ReminderPriority.MEDIUM)
        screen(RemindersUiState(editorDraft = draft, editorPage = ReminderEditorPage.PRIORITY)) { nodes ->
            val choices = nodes.filter { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton }
            val selected = choices.single { it.config[SemanticsProperties.Selected] }
            assertEquals("Medium", selected.label())
            assertNull(selected.config.getOrNull(SemanticsProperties.ContentDescription))
            choices.single { it.label() == "High" }.press()
            assertEquals(listOf(draft.copy(priority = ReminderPriority.HIGH)), updates)
        }
    }

    // spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo"
    @Test
    fun dateAndTimeEachHaveOneNamedSwitchWithTheCurrentValue() {
        val draft = ReminderEditorDraft(visit = 1, dueDate = today)
        screen(RemindersUiState(editorDraft = draft)) { nodes ->
            val switches = nodes.filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Switch }
            assertEquals(2, switches.size)
            val date = switches.single { it.label() == "Date" }
            val time = switches.single { it.label() == "Time" }
            assertEquals(ToggleableState.On, date.config[SemanticsProperties.ToggleableState])
            assertEquals(ToggleableState.Off, time.config[SemanticsProperties.ToggleableState])
            date.press()
            time.press()
            assertEquals(listOf(draft.copy(dueDate = null, alertMinutes = null), draft.copy(dueMinute = 540)), updates)
        }
    }

    // spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo"
    @Test
    fun theKeyboardsNextKeyMovesFromTheTitleToTheNotes() {
        screen(RemindersUiState(editorDraft = ReminderEditorDraft(visit = 1, title = "Pack"))) { nodes ->
            fun field(name: String) = nodes.first().walk().single {
                it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(name) &&
                    SemanticsActions.OnImeAction in it.config
            }
            assertTrue(field(REMINDERS_TITLE_LABEL).config[SemanticsActions.RequestFocus].action!!.invoke())
            assertTrue(field(REMINDERS_TITLE_LABEL).config[SemanticsActions.OnImeAction].action!!.invoke())
            assertTrue(field(REMINDERS_NOTES_LABEL).config[SemanticsProperties.Focused])
        }
    }

    // spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo"
    @Test
    fun snoozeTimesFollowThePhonesTimeZoneAfterReturningToTheApp() {
        val before = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
            Robolectric.buildActivity(RemindersActivity::class.java).setup().use { controller ->
                val task = ViewModelProvider(controller.get())[RemindersTask::class.java]
                val snoozed = ReminderItem(
                    id = "trip", title = "Board", dueDate = "2098-12-08",
                    snoozedUntilMs = Instant.parse("2098-12-08T21:15:00Z").toEpochMilli(),
                )
                AlphaRemindersDatabase(task.getApplication()).use { SqliteRemindersPersistence(it).upsertItem(snoozed) }
                task.storage.value.store.reloadLocal()
                task.storage.value.store.openSmartView(ReminderSmartView.SCHEDULED)
                fun shown(): List<String?> {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
                    val root = requireNotNull(controller.get().window.decorView.composeRoot())
                    root.measureAndLayoutForTest()
                    return root.semanticsOwner.rootSemanticsNode.walk().flatMap { node ->
                        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                    }
                }
                assertTrue(shown().toString(), "Snoozed Mon, Dec 8 4:15 PM" in shown())
                controller.pause()
                TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
                controller.resume()
                assertTrue(shown().toString(), "Snoozed Mon, Dec 8 1:15 PM" in shown())
            }
        } finally {
            TimeZone.setDefault(before)
        }
    }

    // spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo"
    @Test
    fun presetsAndCompletionExposeIndependentActionsAndValues() {
        val item = ReminderItem(
            id = "r", title = "Pack",
            subtasks = listOf(ReminderSubtask("a", "Bag", done = true), ReminderSubtask("b", "Book")),
        )
        val state = RemindersUiState(
            lists = listOf(ReminderList(item.listId, "Reminders", isDefault = true)),
            items = listOf(item), navView = ReminderNavView.Smart(ReminderSmartView.ALL), quickPreset = QuickReminderDay.TODAY,
        )
        screen(state) { nodes ->
            val presets = nodes.filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Switch }
            val todayChip = presets.single { it.config[SemanticsProperties.ContentDescription] == listOf("Today") }
            val tomorrow = presets.single { it.config[SemanticsProperties.ContentDescription] == listOf("Tomorrow") }
            assertEquals(ToggleableState.On, todayChip.config[SemanticsProperties.ToggleableState])
            assertEquals(ToggleableState.Off, tomorrow.config[SemanticsProperties.ToggleableState])
            tomorrow.press()
            val boxes = nodes.filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Checkbox }
            val complete = boxes.single {
                it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Complete Pack")
            }
            val bag = boxes.single { it.label() == "Bag" }
            val book = boxes.single { it.label() == "Book" }
            assertEquals(ToggleableState.Off, complete.config[SemanticsProperties.ToggleableState])
            assertEquals(ToggleableState.On, bag.config[SemanticsProperties.ToggleableState])
            assertEquals(ToggleableState.Off, book.config[SemanticsProperties.ToggleableState])
            val targets = listOf(todayChip, tomorrow, complete, bag, book).map { it.touchBoundsInRoot }
            targets.forEachIndexed { index, target ->
                assertTrue("Target $index $target", target.width >= 48 && target.height >= 48)
                assertTrue("Overlapping target $index in $targets", targets.take(index).none { it.overlaps(target) })
            }
            bag.press()
            book.press()
            complete.press()
            assertEquals(listOf("tomorrow", "toggle r a", "toggle r b", "complete r"), actions)
        }
    }
}

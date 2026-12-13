package ai.alphacompute.nativeapp.reminders

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class RemindersAccessibilityTest {
    private val actions = mutableListOf<String>()
    private val updates = mutableListOf<ReminderEditorDraft>()
    private val listUpdates = mutableListOf<ReminderListDraft>()
    private val today = "2026-12-13"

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

    private fun screen(state: RemindersUiState, check: (List<SemanticsNode>) -> Unit) {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            var listWindow: View? = null
            controller.get().setContentView(view)
            view.setContent {
                RemindersScreen(
                    editorToday = today, uiState = state,
                    onOpenSmartView = {}, onOpenCustomList = {}, onNavigateToOverview = {},
                    onSetSortMenuOpen = {}, onSetSortKey = {}, onToggleShowCompleted = {},
                    onSetPriorityFilter = {}, onSearchChange = {}, onQuickTitleChange = {},
                    onQuickPresetChange = { actions.add(it) }, onQuickAddSubmit = {}, onOpenNewEditor = {},
                    onOpenEditEditor = { actions.add("open $it") },
                    onUpdateDraft = { updates.add(it(requireNotNull(state.editorDraft))) },
                    onSetEditorPage = {}, onSaveDraft = {}, onCloseEditor = {},
                    onToggleComplete = { actions.add("complete $it") },
                    onSnooze = { _, _ -> }, onToggleFlag = {},
                    onToggleSubtask = { id, sub -> actions.add("toggle $id $sub") },
                    onDelete = {}, onUndoDelete = {}, onDismissUndoDelete = {},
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
            view.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 320, 640)
            val window = if (state.listDraft == null) view else {
                shadowOf(Looper.getMainLooper()).idle()
                requireNotNull(listWindow)
            }
            check(requireNotNull(window.composeRoot()).semanticsOwner.rootSemanticsNode.walk())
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
    fun presetsAndCompletionExposeIndependentActionsAndValues() {
        val item = ReminderItem(
            id = "r", title = "Pack",
            subtasks = listOf(ReminderSubtask("a", "Bag", done = true), ReminderSubtask("b", "Book")),
        )
        val state = RemindersUiState(
            lists = listOf(ReminderList(item.listId, "Reminders", isDefault = true)),
            items = listOf(item), navView = ReminderNavView.Smart(ReminderSmartView.ALL), quickPreset = "today",
        )
        screen(state) { nodes ->
            val presets = nodes.filter { it.config.getOrNull(SemanticsProperties.Selected) != null }
            val todayChip = presets.single { it.label() == "Today" }
            val tomorrow = presets.single { it.label() == "Tomorrow" }
            assertEquals(true, todayChip.config[SemanticsProperties.Selected])
            assertEquals(false, tomorrow.config[SemanticsProperties.Selected])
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

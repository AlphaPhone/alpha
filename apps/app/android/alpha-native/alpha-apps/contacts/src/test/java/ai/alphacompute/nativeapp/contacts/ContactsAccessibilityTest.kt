package ai.alphacompute.nativeapp.contacts

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class ContactsAccessibilityTest {
    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    // spec/app/contacts/index.md, "Story: Browse my contacts"
    @Test
    fun compactDirectorySeparatesOpenCallMessageFavoriteAndLetterTargets() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            val state = ContactsUiState(
                contacts = listOf(
                    ContactRecord("sys-1", displayName = "Alex", phones = listOf(ContactPhone("555-0101"))),
                    ContactRecord("sys-2", displayName = "Blair"),
                ),
                dataSource = ContactsDataSource.SYSTEM_PROVIDER,
                permissions = ContactsPermissionsSnapshot(readContacts = true, writeContacts = true),
            )
            val actions = mutableListOf<String>()
            val placements = ContactsPlacements {}
            view.setContent {
                ContactsDirectoryScreen(
                    uiState = state, placements = placements,
                    onSearchPillPlaced = { _, _ -> }, onFilterChange = {}, onSearchChange = {},
                    onSelectContact = { actions.add("open ${it.id}") },
                    onToggleFavorite = { actions.add("favorite $it") },
                    onCallNumber = { actions.add("call $it") },
                    onMessageNumber = { actions.add("message $it") },
                    onNewContact = {}, onRequestPermissions = {},
                )
            }
            view.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 320, 640)
            val nodes = (view.getChildAt(0) as ViewRootForTest).semanticsOwner.rootSemanticsNode.walk()
            val rows = nodes.filter { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Open contact" }
            assertEquals(2, rows.size)
            val buttons = listOf("Call Alex", "Message Alex", "Add Blair to favorites").map { label ->
                nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(label) }
            }
            val letters = listOf("A", "B").map { letter ->
                nodes.single { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Jump to $letter" }
            }
            val targets = (rows + buttons + letters).map { it.touchBoundsInRoot }
            targets.forEachIndexed { index, target ->
                assertTrue("Target $index $target", target.width >= 48 && target.height >= 48)
                assertTrue(targets.take(index).none { it.overlaps(target) })
            }
            assertTrue(buttons.last().touchBoundsInRoot.right <= letters.first().touchBoundsInRoot.left)
            for (button in buttons) assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(listOf("call 555-0101", "message 555-0101", "favorite sys-2"), actions)
        }
    }
}

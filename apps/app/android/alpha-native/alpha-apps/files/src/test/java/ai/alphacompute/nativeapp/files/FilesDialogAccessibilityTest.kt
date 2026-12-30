package ai.alphacompute.nativeapp.files

import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-rEG-ldrtl-w320dp-h640dp-mdpi")
class FilesDialogAccessibilityTest {
    private val actions = mutableListOf<String>()
    private val storage = FilesUiState(section = FilesSection.BROWSE, hasAllFilesAccess = true, isHomeScreen = false)
    private val placements = ScreenPlacements(FilesControlGroup.MAIN) {}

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

    @Composable
    private fun FileDialogs(state: FilesUiState, deleteReady: Boolean = true) {
        RenderFilesDialogs(
            palette = rememberFilesPalette(), uiState = state,
            onCloseInfo = {}, onPreviewEntry = {}, onOpenExternal = {}, onShare = {},
            onRequestRename = {}, onRequestDelete = {},
            onRequestRestore = { actions.add("Restore") }, deleteReady = deleteReady,
            onConfirmDelete = { actions.add(it.id) }, onDismissDelete = { actions.add("Cancel") },
            onDraftNameChange = {}, onConfirmName = { actions.add(it.name) },
            onDismissName = { actions.add("Cancel") },
        )
    }

    private fun dialog(content: @Composable () -> Unit, check: (ViewRootForTest) -> Unit) {
        RuntimeEnvironment.setFontScale(2f)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val view = ComposeView(controller.get())
            controller.get().setContentView(view)
            view.setContent {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalFilesPlacements provides placements,
                    content = content,
                )
            }
            val display = view.resources.displayMetrics
            view.measure(
                View.MeasureSpec.makeMeasureSpec(display.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(display.heightPixels, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, display.widthPixels, display.heightPixels)
            shadowOf(Looper.getMainLooper()).idle()
            val window = requireNotNull(requireNotNull(ShadowDialog.getLatestDialog()).window)
            val root = requireNotNull(window.decorView.composeRoot())
            root.measureAndLayoutForTest()
            check(root)
        }
    }

    private fun ViewRootForTest.scrollToActions(requireScroll: Boolean = false) {
        val scroll = semanticsOwner.unmergedRootSemanticsNode.walk().single {
            it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
        }
        val range = scroll.config[SemanticsProperties.VerticalScrollAxisRange]
        val distance = range.maxValue()
        if (requireScroll) assertTrue(distance > 0)
        if (distance > 0) {
            val clock = object : MonotonicFrameClock {
                var frame = 0L
                override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                    check(++frame <= 180) { "Dialog scroll did not settle" }
                    return onFrame(frame * 16_666_667L)
                }
            }
            val scrollBy = scroll.config[SemanticsActions.ScrollByOffset]
            runBlocking(clock) { scrollBy(Offset(0f, distance)) }
            Snapshot.sendApplyNotifications()
            measureAndLayoutForTest()
            assertEquals(distance, range.value(), 0f)
        }
        assertTrue(actions.isEmpty())
    }

    private fun ViewRootForTest.checkButtons(cancel: String, confirm: String): Pair<SemanticsNode, SemanticsNode> {
        val labels = semanticsOwner.unmergedRootSemanticsNode.walk()
        val controls = semanticsOwner.rootSemanticsNode.walk()
        fun button(name: String): SemanticsNode {
            val node = controls.single { it.label() == name && it.config.getOrNull(SemanticsActions.OnClick) != null }
            val target = node.boundsInRoot
            val label = labels.single { it.label() == name && target.contains(it.boundsInRoot.center) }
            val results = mutableListOf<TextLayoutResult>()
            assertTrue(label.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results))
            val layout = results.single()
            val box = label.boundsInRoot
            val message = "Label $name in $box with layout ${layout.size} and target $target"
            assertEquals(2f, layout.layoutInput.density.fontScale, 0f)
            assertEquals(LayoutDirection.Rtl, layout.layoutInput.layoutDirection)
            assertEquals(name, layout.layoutInput.text.text)
            assertTrue(message, target.height >= 48f && target.width >= 48f)
            assertFalse(message, layout.didOverflowHeight)
            assertTrue(message, box.width >= layout.size.width && box.height >= layout.size.height)
            assertEquals(message, name.length, layout.getLineEnd(layout.lineCount - 1))
            for (line in 0 until layout.lineCount) {
                val left = box.left + layout.getLineLeft(line)
                val right = box.left + layout.getLineRight(line)
                val bounds = "$message, line $line in [$left, $right]"
                assertFalse(message, layout.isLineEllipsized(line))
                assertTrue(bounds, left >= target.left && right <= target.right)
                assertTrue(bounds, left >= box.left && right <= box.right)
                assertTrue(message, layout.getLineTop(line) >= 0f && layout.getLineBottom(line) <= box.height)
            }
            return node
        }
        val dismiss = button(cancel)
        val commit = button(confirm)
        assertFalse(dismiss.touchBoundsInRoot.overlaps(commit.touchBoundsInRoot))
        return dismiss to commit
    }

    // spec/app/files/index.md, "Story: Change my files"
    @Test
    fun aLongNameKeepsBothDeleteActionsReachableWithoutExposingTheName() {
        val name = "A".repeat(220) + ".pdf"
        val file = FileEntry("original", name, storage.rootPath + "/" + name, null, false, 1L, 0L, "application/pdf")
        dialog({ FileDialogs(storage.copy(entries = listOf(file), deleteTarget = file)) }) { root ->
            val nodes = root.semanticsOwner.unmergedRootSemanticsNode.walk()
            assertTrue(nodes.any { it.label() == "Move to Trash?" })
            assertTrue(nodes.any { it.label() == name })
            root.scrollToActions(requireScroll = true)
            assertEquals(setOf(FILES_DELETE_LABEL), placements.visible(FilesControlGroup.OWNER))
            val (_, delete) = root.checkButtons(FILES_CANCEL_LABEL, FILES_DELETE_LABEL)
            delete.press()
            assertEquals(listOf("original"), actions)
        }
    }

    // spec/app/files/index.md, "Story: Change my files"
    @Test
    fun restoreAndEraseHaveDistinctActionsAndCannotRunWhileBusy() {
        val entry = FileEntry("trashed", "receipt.pdf", storage.rootPath + "/receipt.pdf", null, false, 1L, 0L, "application/pdf")
        for ((action, label) in listOf(FilesTrashAction.RESTORE to "Restore", FilesTrashAction.ERASE to "Delete forever")) {
            val state = storage.copy(deleteTarget = entry, trashAction = action)
            dialog({ FileDialogs(state, deleteReady = false) }) { root ->
                root.scrollToActions()
                val (cancel, confirm) = root.checkButtons(FILES_CANCEL_LABEL, label)
                assertTrue(confirm.config.contains(SemanticsProperties.Disabled))
                assertFalse(cancel.config.contains(SemanticsProperties.Disabled))
                assertEquals(setOf(label), placements.visible(FilesControlGroup.OWNER))
                assertTrue(actions.isEmpty())
            }
        }
    }

    // spec/app/files/index.md, "Story: Change my files"
    @Test
    fun translatedRenameActionsWrapWithoutClippingOrOverlapping() {
        val cancel = "Umbenennen abbrechen"
        val confirm = "Datei umbenennen"
        dialog({
            FilesCardDialog(
                palette = rememberFilesPalette(), title = "Umbenennen",
                cancelLabel = cancel, confirmLabel = confirm,
                onDismiss = { actions.add("dismiss") }, onConfirm = { actions.add("confirm") },
            )
        }) { root ->
            root.scrollToActions()
            val (dismiss, commit) = root.checkButtons(cancel, confirm)
            assertTrue(dismiss.boundsInRoot.bottom <= commit.boundsInRoot.top)
            dismiss.press()
            assertEquals(listOf("dismiss"), actions)
        }
    }

    // spec/app/files/index.md, "Story: Change my files"
    @Test
    @Config(qualifiers = "ar-rEG-ldrtl-w640dp-h320dp-land-mdpi")
    fun landscapeKeepsNewFolderEditableAndCreateOwnerOnly() {
        val draft = NewFolderDraft("Private plans")
        dialog({ FileDialogs(storage.copy(nameDraft = draft)) }) { root ->
            assertTrue(FILES_FOLDER_NAME_LABEL in placements.visible(draft.group))
            root.scrollToActions()
            val offered = placements.visible(draft.group)
            assertTrue(FILES_CANCEL_LABEL in offered)
            assertFalse("Create" in offered)
            assertFalse(draft.name in offered)
            val (_, create) = root.checkButtons(FILES_CANCEL_LABEL, "Create")
            create.press()
            assertEquals(listOf(draft.name), actions)
        }
    }

    // spec/app/files/index.md, "Story: Change my files"
    @Test
    @Config(qualifiers = "ar-rEG-ldrtl-w640dp-h320dp-land-mdpi")
    fun landscapeKeepsRenameEditableAndCancellationReachable() {
        val entry = FileEntry("item", "Trips", storage.rootPath + "/Trips", null, true, 0L, 0L, "inode/directory")
        val store = FilesStore(storage.copy(entries = listOf(entry)))
        assertTrue(store.toggleSelection(entry))
        store.openInfo(entry)
        store.openRenameDialog(entry)
        store.updateDraftName("Private plans")
        val shown = store.uiState.value
        val draft = requireNotNull(shown.nameDraft)
        dialog({
            FilesSelectionHeader(rememberFilesPalette(), shown, {}, {}, {})
            FileDialogs(shown)
        }) { root ->
            val visible = placements.visible(draft.group)
            assertTrue(FILES_NAME_LABEL in visible)
            assertFalse(draft.name in visible || entry.name in visible)
            root.scrollToActions()
            assertTrue(FILES_CANCEL_LABEL in placements.visible(draft.group))
            val (cancel, _) = root.checkButtons(FILES_CANCEL_LABEL, FILES_RENAME_LABEL)
            cancel.press()
            assertEquals(listOf("Cancel"), actions)
        }
    }
}

package ai.alphacompute.nativeapp.contacts

import android.Manifest
import android.app.Activity
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Looper
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModelProvider
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class ContactsAccessibilityTest {
    @After
    fun finishFrames() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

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
                    onNewContact = {}, accessAsked = false, onRequestPermissions = {},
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

    class AddressBook : ContentProvider() {
        val db: SQLiteDatabase = SQLiteDatabase.create(null).apply {
            execSQL("CREATE TABLE contacts (_id INTEGER PRIMARY KEY, lookup, display_name, starred DEFAULT 0, contact_last_updated_timestamp INTEGER DEFAULT 1, photo_uri, photo_thumb_uri)")
            execSQL("CREATE TABLE raw_contacts (_id INTEGER PRIMARY KEY, contact_id INTEGER, deleted DEFAULT 0)")
            execSQL("CREATE TABLE data (_id INTEGER PRIMARY KEY, contact_id DEFAULT 7, raw_contact_id INTEGER, mimetype, is_primary DEFAULT 0, is_super_primary DEFAULT 0, data1, data2, data3, data4)")
        }

        fun save(name: String, vararg rows: Triple<String, String, Int>) {
            db.execSQL("INSERT INTO contacts (_id, lookup, display_name) VALUES (7, 'key', ?)", arrayOf(name))
            db.execSQL("INSERT INTO raw_contacts (_id, contact_id) VALUES (7, 7)")
            for ((mime, value, type) in rows) {
                db.execSQL("INSERT INTO data (raw_contact_id, mimetype, data1, data2) VALUES (7, ?, ?, ?)", arrayOf<Any>(mime, value, type))
            }
        }

        fun rows(): List<List<String?>> =
            db.rawQuery("SELECT mimetype, data1, data2, data3 FROM data ORDER BY mimetype, _id", null).use { row ->
                buildList { while (row.moveToNext()) add((0..3).map(row::getString)) }
            }

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor =
            db.query(uri.pathSegments[0], projection, selection, args, null, null, sort)
        override fun insert(uri: Uri, values: ContentValues?): Uri =
            ContentUris.withAppendedId(uri, db.insertOrThrow(uri.pathSegments[0], null, values))
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?): Int =
            db.update(uri.pathSegments[0], values, selection, args)
        override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int =
            db.delete(uri.pathSegments[0], selection, args)
    }

    private val application get() = RuntimeEnvironment.getApplication()
    private val phoneMime = CommonDataKinds.Phone.CONTENT_ITEM_TYPE
    private val emailMime = CommonDataKinds.Email.CONTENT_ITEM_TYPE
    private val nameMime = CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE

    private fun addressBook(): AddressBook =
        Robolectric.buildContentProvider(AddressBook::class.java).create(ContactsContract.AUTHORITY).get()

    private fun allowContacts() =
        shadowOf(application).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    // spec/app/contacts/index.md, "Story: Add or change a contact"
    @Test
    fun editingAnImportedContactNamesItAndKeepsEveryOtherValueAsTyped() {
        allowContacts()
        val book = addressBook()
        book.save(
            "(415) 555-0100",
            Triple(phoneMime, "4155550100", CommonDataKinds.Phone.TYPE_MOBILE),
            Triple(phoneMime, "4155550199", CommonDataKinds.Phone.TYPE_FAX_WORK),
            Triple(emailMime, "ada@example.org", CommonDataKinds.Email.TYPE_HOME),
            Triple(emailMime, "ada@example.net", CommonDataKinds.Email.TYPE_MOBILE),
        )
        val store = ContactsStore(AndroidContactsSystemProvider(application))
        store.refreshFromSystemProvider()
        for (name in listOf("Ada", "Ada Lovelace")) {
            val visit = requireNotNull(store.openEditContactDraft("sys-7"))
            store.updateDraftField(visit, ContactDraftField.NAME, name)
            store.updateDraftField(visit, ContactDraftField.PHONE, "4155550111")
            store.updateDraftField(visit, ContactDraftField.EMAIL, "ada@example.com")
            assertNotNull(store.saveDraft(visit))
            assertEquals(
                listOf(
                    listOf(emailMime, "ada@example.com", "1", null),
                    listOf(emailMime, "ada@example.net", "4", null),
                    listOf(nameMime, name, null, null),
                    listOf(phoneMime, "(415) 555-0111", "2", null),
                    listOf(phoneMime, "(415) 555-0199", "4", null),
                ),
                book.rows(),
            )
        }
    }

    private fun <T : Any> await(read: () -> T?): T {
        val deadline = System.nanoTime() + 20_000_000_000L
        do {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            read()?.let { return it }
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
        error("Contacts did not settle")
    }

    private fun View.roots(): List<ViewRootForTest> = listOfNotNull(this as? ViewRootForTest) +
        ((this as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { group.getChildAt(it).roots() } }).orEmpty()

    private fun Activity.press(label: String) {
        val button = await {
            window.decorView.roots().flatMap { it.semanticsOwner.rootSemanticsNode.walk() }.firstOrNull { node ->
                node.config.getOrNull(SemanticsActions.OnClick) != null &&
                    (node.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(label) ||
                        node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == label)
            }
        }
        assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
    }

    // spec/app/contacts/index.md, "After asking, the control opens Android's Settings"; spec/app/contacts/index.md, "Access that arrives is used at once, and access that goes closes everything that shows or changes a contact"
    @Test
    fun aNumberHandedOverWithoutAccessWaitsForTheOwnerToAllowContacts() {
        addressBook().save("Flowers", Triple(phoneMime, "1-800-FLOWERS", CommonDataKinds.Phone.TYPE_WORK))
        val handoff = Intent(ContactsIntentParser.ACTION_SHOW_OR_CREATE, Uri.parse("tel:5550101234"))
        Robolectric.buildActivity(ContactsActivity::class.java, handoff).setup().use { controller ->
            val activity = controller.get()
            val store = ViewModelProvider(activity)[ContactsTask::class.java].store
            activity.press("Allow")
            val asked = shadowOf(activity).lastRequestedPermission
            assertTrue(Manifest.permission.READ_CONTACTS in asked.requestedPermissions)
            activity.onRequestPermissionsResult(
                asked.requestCode, asked.requestedPermissions, IntArray(asked.requestedPermissions.size) { PackageManager.PERMISSION_DENIED },
            )
            shadowOf(activity).clearNextStartedActivities()
            activity.press("Open Settings")
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, shadowOf(activity).nextStartedActivity.action)
            controller.pause()
            allowContacts()
            controller.resume()
            assertEquals("5550101234", await { store.uiState.value.draft }.phoneNumber)

            store.closeDraft()
            for (action in listOf("Call Flowers", "Message Flowers")) {
                store.clearStatusBanner()
                activity.press(action)
                assertNotNull(action, store.uiState.value.statusBanner)
                assertNull(action, shadowOf(activity).nextStartedActivity)
            }
        }
    }
}

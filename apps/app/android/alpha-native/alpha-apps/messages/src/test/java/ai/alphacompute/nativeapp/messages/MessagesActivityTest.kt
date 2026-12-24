package ai.alphacompute.nativeapp.messages

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.provider.MediaStore
import android.text.SpannableString
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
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
@Config(sdk = [34])
class MessagesActivityTest {
    class ComposerActivity : ComponentActivity() {
        internal lateinit var composer: CarrierComposer

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val thread = MessageThread(
                id = "msg-1", senderName = "Maya", phoneNumber = "+14155550142", transport = MessageTransportKind.SMS,
                lastUpdatedEpochSec = 0L, timeLabel = "", unreadCount = 0, messages = emptyList(),
            )
            setContent {
                composer = rememberCarrierComposer(thread, "", 0L, DEVICE_DRAFTS, 1L, { true }, {}, {}, null)
            }
        }
    }

    @After
    fun finishFrames() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

    private fun <T : Any> await(read: () -> T?): T {
        val deadline = System.nanoTime() + 20_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            read()?.let { return it }
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
        error("Messages did not settle")
    }

    private fun View.roots(): List<ViewRootForTest> = listOfNotNull(this as? ViewRootForTest) +
        ((this as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { group.getChildAt(it).roots() } }).orEmpty()

    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    private fun shown(matches: (SemanticsNode) -> Boolean): SemanticsNode = await {
        WindowInspector.getGlobalWindowViews().flatMap { it.roots() }
            .flatMap { it.semanticsOwner.rootSemanticsNode.walk() }
            .firstOrNull(matches)
    }

    private fun named(label: String): SemanticsNode = shown {
        it.config.getOrNull(SemanticsActions.OnClick) != null &&
            it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(label)
    }

    // spec/app/messages/index.md, "Story: Start a new message"
    @Test
    fun styledTextSharedFromAnotherAppFillsTheNewMessage() {
        val share = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, SpannableString("Styled note") as CharSequence)
        Robolectric.buildActivity(MessagesActivity::class.java, share).setup().use {
            shown { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "Styled note" }
        }
    }

    // spec/app/messages/index.md, "Only the newest read of the open conversation is shown, and it marks the shown messages read only where Alpha is the phone's SMS app"
    @Test
    fun aReceivedPhotoIsShownTheWayItsCameraWasHeld() {
        val context = RuntimeEnvironment.getApplication()
        val jpeg = ByteArrayOutputStream().also {
            Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it)
        }.toByteArray()
        val quarterTurn = byteArrayOf(0xff.toByte(), 0xe1.toByte(), 0, 34) + "Exif\u0000\u0000MM\u0000*".toByteArray() +
            byteArrayOf(0, 0, 0, 8, 0, 1, 1, 0x12, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0, 0, 0, 0, 0)
        val photo = jpeg.copyOf(2) + quarterTurn + jpeg.drop(2)
        shadowOf(context.contentResolver).registerInputStreamSupplier(Uri.parse("content://mms/part/7")) { photo.inputStream() }
        val shown = requireNotNull(loadMmsImage(context, 7L, 512))
        assertEquals(32 to 64, shown.width to shown.height)
    }

    // spec/app/messages/index.md, "A message notification opens its exact conversation once access is available"
    @Test
    fun aNotificationWaitingForAccessLeavesStartChatUsable() {
        val entry = Intent(Intent.ACTION_VIEW, Uri.parse(MessageNotice(false, 7L, 1_764_750_000_000L).route))
            .setComponent(ComponentName(RuntimeEnvironment.getApplication(), MessageNotice.ENTRY))
        Robolectric.buildActivity(MessagesActivity::class.java, entry).setup().use {
            named(MESSAGES_START_CHAT_LABEL).config[SemanticsActions.OnClick].action!!.invoke()
            named(MESSAGES_CANCEL_NEW_CHAT_LABEL)
        }
    }

    // spec/app/messages/composer.md, "The owner attaches up to five pictures, and removes them one by one"
    @Test
    fun aCameraPictureSurvivesRotationBeforeAndAfterItsResultAndKeepsAPlainBackground() {
        for (rotateBeforeResult in listOf(true, false)) {
            Robolectric.buildActivity(ComposerActivity::class.java).setup().use { controller ->
                await { controller.get().composer.takeIf { it.editable } }.capture()
                val request = shadowOf(controller.get()).nextStartedActivityForResult
                val target = request.intent.getParcelableExtra(MediaStore.EXTRA_OUTPUT, Uri::class.java)!!
                val photo = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                    for (x in 24 until 40) for (y in 24 until 40) setPixel(x, y, Color.BLACK)
                }
                controller.get().contentResolver.openOutputStream(target)!!.use {
                    photo.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                if (rotateBeforeResult) controller.recreate()
                assertTrue(
                    controller.get().activityResultRegistry
                        .dispatchResult(request.requestCode, Activity.RESULT_OK, null as Intent?),
                )
                if (!rotateBeforeResult) controller.recreate()
                val sent = await {
                    controller.get().composer.takeIf { it.pictures.isNotEmpty() && !it.busy }
                }.pictures.single()
                assertEquals("image/jpeg", sent.mime)
                val decoded = BitmapFactory.decodeByteArray(sent.bytes, 0, sent.bytes.size)
                assertTrue(Color.red(decoded.getPixel(2, 2)) > 240)
                assertTrue(Color.red(decoded.getPixel(32, 32)) < 16)
                assertEquals(emptyList<String>(), File(controller.get().cacheDir, "mms-camera").list()!!.toList())
            }
        }
    }
}

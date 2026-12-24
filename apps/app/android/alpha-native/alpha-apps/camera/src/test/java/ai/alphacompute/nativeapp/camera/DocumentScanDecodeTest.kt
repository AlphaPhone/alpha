// spec/app/files/scan.md, "Story: Make the PDF, and keep the photo"
package ai.alphacompute.nativeapp.camera

import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.Uri
import android.view.Surface
import androidx.camera.core.ImageCapture
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoOutput
import androidx.exifinterface.media.ExifInterface
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DocumentScanDecodeTest {
    @get:Rule val folder = TemporaryFolder()

    // spec/app/camera/index.md, "The last capture opens in Photos"
    @Test
    fun aCaptureOrScanLendsOneItemOnlyToTheSignedViewer() {
        val photos = CameraActivity.NATIVE_PHOTOS_PACKAGE
        val files = CameraActivity.NATIVE_FILES_PACKAGE
        val match = PackageManager.SIGNATURE_MATCH
        val pdf = "content://media/external/file/13"
        for ((target, uri, type) in listOf(
            Triple(photos, "content://media/external/images/media/11", "image/*"),
            Triple(photos, "content://media/external/video/media/12", "video/*"),
            Triple(files, pdf, "application/pdf"),
        )) {
            val view = requireNotNull(cameraMediaIntent(target, match, uri, type))
            assertEquals(Intent.ACTION_VIEW, view.action)
            assertEquals(target, view.`package`)
            assertEquals(Uri.parse(uri), view.data)
            assertEquals(type, view.type)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, view.flags)
            assertEquals(1, view.clipData?.itemCount)
            assertEquals(view.data, view.clipData?.getItemAt(0)?.uri)
            assertNull(cameraMediaIntent(target, PackageManager.SIGNATURE_NO_MATCH, uri, type))
            assertNull(cameraMediaIntent(target, PackageManager.SIGNATURE_UNKNOWN_PACKAGE, uri, type))
            assertNull(cameraMediaIntent(target, match, "content://other/11", type))
            assertNull(cameraMediaIntent(target, match, "", type))
        }
        val gallery = requireNotNull(cameraMediaIntent(photos, match, null, "image/*"))
        assertEquals(Intent.ACTION_MAIN, gallery.action)
        assertEquals(photos, gallery.`package`)
        assertNull(gallery.clipData)
        assertNull(cameraMediaIntent(files, match, null, "application/pdf"))
        val saved = CameraUiState(lastSavedPdfUri = pdf)
        assertTrue(saved.canOpenSavedPdf(pdf))
        for (other in listOf(
            saved.copy(lastSavedPdfUri = null),
            saved.copy(lastSavedPdfUri = "content://media/external/file/14"),
            saved.copy(launchMode = CameraLaunchMode.DOCUMENT_SCAN),
            saved.copy(launchMode = CameraLaunchMode.STILL_IMAGE_SECURE),
            saved.copy(countdownRemainingSec = 3),
            saved.copy(isSavingPdf = true),
        )) assertFalse(other.canOpenSavedPdf(pdf))
    }

    @Test
    fun scannedCodesOpenTheAppThatDeclaresTheirSchemeWithTheTextMessageApart() {
        for ((raw, uri, message) in listOf(
            Triple("HTTPS://EXAMPLE.COM/A", "https://EXAMPLE.COM/A", null),
            Triple("TEL:+14155550199", "tel:+14155550199", null),
            Triple("MAILTO:team@example.com", "mailto:team@example.com", null),
            Triple("GEO:37.7749,-122.4194", "geo:37.7749,-122.4194", null),
            Triple("SGNL://chat?phone=1", "sgnl://chat?phone=1", null),
            Triple("SMSTO:+14155550199:Hi, call me: ok?", "smsto:+14155550199", "Hi, call me: ok?"),
            Triple("sms:+14155550199?body=At%2010:30", "sms:+14155550199?body=At%2010:30", null),
        )) {
            val code = requireNotNull(QrPayloadParser.parse(raw))
            assertEquals(Uri.parse(uri) to message, code.uri to code.message)
        }
    }

    // spec/app/camera/index.md, "Story: Take photos and videos"; spec/app/camera/recording.md, "Story: Record a video"; spec/app/files/scan.md, "Story: Arrange the pages"
    @Test
    fun eachShutterUsesTheLatestTiltButAClipKeepsItsStartingRotation() {
        val context = RuntimeEnvironment.getApplication()
        for (camera in listOf(CameraActivity::class.java, SecureCameraActivity::class.java)) {
            val activity = context.packageManager.getActivityInfo(ComponentName(context, camera), 0)
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.screenOrientation)
        }
        val manager = requireNotNull(context.getSystemService(SensorManager::class.java))
        val sensors = shadowOf(manager)
        val accelerometer = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            ?: ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER).also { sensors.addSensor(it) }
        fun reading(x: Float, y: Float, z: Float = 0f) = SensorEventBuilder.newBuilder()
            .setSensor(accelerometer).setValues(floatArrayOf(x, y, z)).build()
        fun tilt(x: Float, y: Float, z: Float = 0f) {
            sensors.sendSensorEventToListeners(reading(x, y, z), accelerometer)
        }
        val photo = ImageCapture.Builder().build()
        val page = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
        val clip = VideoCapture.withOutput(VideoOutput { it.willNotProvideSurface() })
        val orientation = CaptureOrientation(context)
        val before = sensors.listeners.toSet()
        try {
            orientation.observe(true)
            orientation.observe(true)
            val previous = (sensors.listeners - before).single()
            tilt(0f, 9.8f)
            orientation.atShutter(photo, null)
            assertEquals(Surface.ROTATION_0, photo.targetRotation)
            tilt(9.8f, 0f)
            orientation.atStart(clip, null)
            assertEquals(Surface.ROTATION_90, clip.targetRotation)
            tilt(-9.8f, 0f)
            tilt(0f, 0f, 9.8f)
            orientation.atShutter(photo, null)
            orientation.atShutter(page, null)
            assertEquals(Surface.ROTATION_270, photo.targetRotation)
            assertEquals(Surface.ROTATION_270, page.targetRotation)
            assertEquals(Surface.ROTATION_90, clip.targetRotation)
            tilt(0f, -9.8f)
            orientation.atStart(clip, null)
            assertEquals(Surface.ROTATION_180, clip.targetRotation)
            orientation.observe(false)
            assertEquals(before, sensors.listeners.toSet())
            orientation.observe(true)
            previous.onSensorChanged(reading(9.8f, 0f))
            orientation.atShutter(page, null)
            assertEquals(Surface.ROTATION_0, page.targetRotation)
            tilt(9.8f, 0f)
            orientation.atShutter(page, null)
            assertEquals(Surface.ROTATION_90, page.targetRotation)
        } finally {
            orientation.observe(false)
        }
        assertEquals(before, sensors.listeners.toSet())
    }

    private fun rotatedJpeg(): File {
        val file = folder.newFile("landscape.jpg")
        val image = Bitmap.createBitmap(3072, 1536, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(Color.BLUE)
            Canvas(image).drawRect(0f, 0f, 1536f, 1536f, Paint().apply { color = Color.RED })
            file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        } finally {
            image.recycle()
        }
        ExifInterface(file.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        return file
    }

    @Test
    fun rotatedScanAndThumbnailKeepTopAndBottomAndRespectPixelBounds() = runBlocking {
        val raw = rotatedJpeg()
        val inline = requireNotNull(decodeSmallThumbnail(RuntimeEnvironment.getApplication(), Uri.fromFile(raw)))
        try {
            assertEquals(256, inline.width)
            assertEquals(512, inline.height)
            assertTrue(Color.red(inline.getPixel(128, 64)) > 200)
            assertTrue(Color.blue(inline.getPixel(128, 448)) > 200)
        } finally {
            inline.recycle()
        }
        val thumbnail = requireNotNull(DocumentPdfExporter.loadPageThumbnail(raw.absolutePath, 180))
        try {
            assertEquals(90, thumbnail.width)
            assertEquals(180, thumbnail.height)
            assertTrue(Color.red(thumbnail.getPixel(45, 30)) > 200)
            assertTrue(Color.blue(thumbnail.getPixel(45, 150)) > 200)
        } finally {
            thumbnail.recycle()
        }
        val page = requireNotNull(
            DocumentPdfExporter.processCapturedPage(raw, folder.root, DocumentFilterMode.ORIGINAL, "sample"),
        )
        val decoded = requireNotNull(DocumentPdfExporter.loadPageThumbnail(page.absolutePath, 2048))
        try {
            assertTrue(decoded.height > decoded.width)
            assertTrue(decoded.height in 1025..2048)
            assertTrue(Color.red(decoded.getPixel(decoded.width / 2, decoded.height / 4)) > 200)
            assertTrue(Color.blue(decoded.getPixel(decoded.width / 2, decoded.height * 3 / 4)) > 200)
        } finally {
            decoded.recycle()
        }
    }

    @Test
    fun brokenInputLeavesNoPartialPage() = runBlocking {
        val broken = folder.newFile("broken.jpg").apply { writeText("not a photo") }
        assertNull(DocumentPdfExporter.loadPageThumbnail(broken.absolutePath))
        assertNull(DocumentPdfExporter.processCapturedPage(broken, folder.root, DocumentFilterMode.ENHANCED, "broken"))
        assertEquals(listOf(broken), folder.root.listFiles()?.toList())
    }
}

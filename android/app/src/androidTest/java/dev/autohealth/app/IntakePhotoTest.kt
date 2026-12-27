package dev.autohealth.app

import android.graphics.Bitmap
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class IntakePhotoTest {
    @Test fun shrinksRotatesAndStripsOriginalMetadata() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val input = File.createTempFile("test-image", ".jpg", dir)
        try {
            val frame = Bitmap.createBitmap(2000, 1500, Bitmap.Config.ARGB_8888)
            input.outputStream().use { assertTrue(frame.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            frame.recycle()
            ExifInterface(input.path).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, "synthetic metadata")
                setAttribute(ExifInterface.TAG_GPS_LATITUDE, "1/1,2/1,3/1")
                saveAttributes()
            }
            val photo = input.inputStream().use(::preparePhoto)
            assertEquals(1200, photo.preview.width)
            assertEquals(1600, photo.preview.height)
            assertTrue(photo.jpeg.size <= 1_500_000)
            val clean = ExifInterface(photo.jpeg.inputStream())
            assertNull(clean.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
            assertNull(clean.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        } finally {
            input.delete()
        }
    }

    @Test fun refusesUnknownData() {
        assertTrue(runCatching { preparePhoto(ByteArrayInputStream("invalid".toByteArray())) }.isFailure)
    }
}

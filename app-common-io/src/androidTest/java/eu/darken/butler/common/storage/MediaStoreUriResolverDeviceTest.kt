package eu.darken.butler.common.storage

import android.content.ContentValues
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.darken.butler.common.files.LocalPath
import eu.darken.butler.common.files.local.DeviceStorageRule
import io.kotest.matchers.shouldBe
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MediaStoreUriResolverDeviceTest {

    @get:Rule val storage = DeviceStorageRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun downloadUriResolvesToTheDownloadedFile() {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "test.zip")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/${storage.sharedRoot.name}/")
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
        try {
            context.contentResolver.openOutputStream(uri)!!.use { it.write(byteArrayOf(0x50, 0x4b, 0x05, 0x06)) }

            MediaStoreUriResolver(context).resolve(uri) shouldBe
                LocalPath.build(File(storage.sharedRoot, "test.zip"))
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }
}

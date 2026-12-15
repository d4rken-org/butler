package eu.darken.butler.common.storage

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import eu.darken.butler.common.files.LocalPath
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelpers.BaseTest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaStoreUriResolverTest : BaseTest() {

    private lateinit var resolver: MediaStoreUriResolver

    @Before
    fun setup() {
        FakeMediaProvider.rows.clear()
        FakeMediaProvider.queried.clear()
        FakeMediaProvider.failure = null
        Robolectric.setupContentProvider(FakeMediaProvider::class.java, MediaStore.AUTHORITY)
        resolver = MediaStoreUriResolver(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun `a download resolves to the file its row indexes`() {
        val uri = Uri.parse("content://media/external/downloads/16")
        FakeMediaProvider.rows[uri] = "/storage/emulated/0/Download/test.zip"

        resolver.resolve(uri) shouldBe LocalPath.build("/storage/emulated/0/Download/test.zip")
    }

    @Test
    fun `another authority is not queried`() {
        resolver.resolve(Uri.parse("content://com.android.chrome.FileProvider/downloads/test.zip")).shouldBeNull()
        FakeMediaProvider.queried shouldBe emptyList()
    }

    @Test
    fun `a missing row resolves to nothing`() {
        resolver.resolve(Uri.parse("content://media/external/downloads/99")).shouldBeNull()
    }

    @Test
    fun `a null, blank or relative DATA resolves to nothing`() {
        listOf(null, " ", "Download/test.zip").forEachIndexed { i, data ->
            val uri = Uri.parse("content://media/external/downloads/$i")
            FakeMediaProvider.rows[uri] = data
            resolver.resolve(uri).shouldBeNull()
        }
    }

    @Test
    fun `a failing query resolves to nothing`() {
        val uri = Uri.parse("content://media/external/downloads/16")
        FakeMediaProvider.failure = SecurityException("no grant")

        resolver.resolve(uri).shouldBeNull()
    }

    class FakeMediaProvider : ContentProvider() {
        override fun onCreate() = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            queried += uri
            failure?.let { throw it }
            val cursor = MatrixCursor(arrayOf(MediaStore.MediaColumns.DATA))
            if (rows.containsKey(uri)) cursor.addRow(arrayOf(rows[uri]))
            return cursor
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

        companion object {
            val rows = mutableMapOf<Uri, String?>()
            val queried = mutableListOf<Uri>()
            var failure: Exception? = null
        }
    }
}

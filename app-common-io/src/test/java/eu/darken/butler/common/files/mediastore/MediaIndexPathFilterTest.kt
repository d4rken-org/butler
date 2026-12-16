package eu.darken.butler.common.files.mediastore

import eu.darken.butler.common.files.LocalPath
import eu.darken.butler.common.storage.StorageEnvironment
import eu.darken.butler.common.storage.StorageManager2
import eu.darken.butler.common.storage.StorageVolumeX
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import java.io.File

class MediaIndexPathFilterTest : BaseTest() {

    private fun volume(path: String, primary: Boolean): StorageVolumeX = mockk {
        every { directory } returns File(path)
        every { isPrimary } returns primary
    }

    private val storageManager: StorageManager2 = mockk {
        every { storageVolumes } returns listOf(
            volume("/storage/emulated/0", primary = true),
            volume("/storage/ABCD-1234", primary = false),
        )
    }

    private val storageEnvironment: StorageEnvironment = mockk {
        every { ourPublicDirs } returns listOf(
            LocalPath.build("/storage/emulated/0/Android/data/eu.darken.butler"),
            LocalPath.build("/storage/emulated/0/Android/media/eu.darken.butler"),
        )
        every { ourPrivateDirs } returns listOf(LocalPath.build("/data/user/0/eu.darken.butler"))
    }

    private val filter = MediaIndexPathFilter(storageEnvironment, storageManager)
    private val roots = filter.currentRoots()

    private fun scanPathOf(path: String): String? = filter.scanPathOrNull(LocalPath.build(path), roots)?.path

    @Test
    fun `roots come from the mounted volumes`() {
        roots.volumes shouldBe listOf(LocalPath.build("/storage/emulated/0"), LocalPath.build("/storage/ABCD-1234"))
        roots.primary shouldBe LocalPath.build("/storage/emulated/0")
    }

    @Test
    fun `shared and removable storage are kept`() {
        scanPathOf("/storage/emulated/0/DCIM/Camera/photo.jpg") shouldBe "/storage/emulated/0/DCIM/Camera/photo.jpg"
        scanPathOf("/storage/emulated/0/song.mp3") shouldBe "/storage/emulated/0/song.mp3"
        scanPathOf("/storage/ABCD-1234/Pictures/photo.jpg") shouldBe "/storage/ABCD-1234/Pictures/photo.jpg"
        scanPathOf("/storage/emulated/0/Backup/Android/data/photo.jpg") shouldBe
            "/storage/emulated/0/Backup/Android/data/photo.jpg"
        scanPathOf("/storage/emulated/0/Android/media/com.other/photo.jpg") shouldBe
            "/storage/emulated/0/Android/media/com.other/photo.jpg"
    }

    @Test
    fun `primary storage aliases are normalized`() {
        scanPathOf("/sdcard/DCIM/photo.jpg") shouldBe "/storage/emulated/0/DCIM/photo.jpg"
        scanPathOf("/storage/self/primary/Music/song.mp3") shouldBe "/storage/emulated/0/Music/song.mp3"
    }

    @Test
    fun `volume roots and paths outside of any volume are dropped`() {
        scanPathOf("/storage/emulated/0") shouldBe null
        scanPathOf("/storage/ABCD-1234") shouldBe null
        scanPathOf("/data/local/tmp/photo.jpg") shouldBe null
        scanPathOf("/storage/emulated/10/photo.jpg") shouldBe null
        scanPathOf("/mnt/media_rw/ABCD-1234/photo.jpg") shouldBe null
        scanPathOf("/storage/emulated/0-other/photo.jpg") shouldBe null
    }

    @Test
    fun `app-private areas are dropped`() {
        scanPathOf("/storage/emulated/0/Android/data/com.other/files/photo.jpg") shouldBe null
        scanPathOf("/storage/emulated/0/android/DATA/com.other/photo.jpg") shouldBe null
        scanPathOf("/storage/emulated/0/Android/obb/com.other/main.obb") shouldBe null
        scanPathOf("/storage/ABCD-1234/Android/data/com.other/photo.jpg") shouldBe null
        scanPathOf("/sdcard/Android/obb/com.other/main.obb") shouldBe null
    }

    @Test
    fun `Butler's own directories are dropped`() {
        scanPathOf("/storage/emulated/0/Android/data/eu.darken.butler/cache/.trash/photo.jpg_1a2b3c4d") shouldBe null
        scanPathOf("/storage/emulated/0/Android/media/eu.darken.butler/photo.jpg") shouldBe null
        scanPathOf("/data/user/0/eu.darken.butler/cache/photo.jpg") shouldBe null
    }

    @Test
    fun `Butler's in-flight artifacts are dropped`() {
        scanPathOf("/storage/emulated/0/Notes/todo.txt.butler-save-tmp-1a2b3c4d") shouldBe null
        scanPathOf("/storage/emulated/0/Notes/todo.txt.butler-save-bak-1a2b3c4d") shouldBe null
        scanPathOf("/storage/emulated/0/DCIM/.1a2b3c4d.part.photo.jpg") shouldBe null
        scanPathOf("/storage/emulated/0/DCIM/.1a2b3c4d.backup.photo.jpg") shouldBe null
        scanPathOf("/storage/emulated/0/Download/.archive.zip.1a2b3c4d.part") shouldBe null
        scanPathOf("/storage/emulated/0/DCIM/.1a2b3c4d.rename") shouldBe null
    }

    @Test
    fun `names that only resemble artifacts are kept`() {
        MediaIndexPathFilter.isCandidateName("todo.txt") shouldBe true
        MediaIndexPathFilter.isCandidateName("movie.part") shouldBe true
        MediaIndexPathFilter.isCandidateName(".hidden.jpg") shouldBe true
        MediaIndexPathFilter.isCandidateName("photo.butler-save-tmp-notatoken") shouldBe true
        MediaIndexPathFilter.isCandidateName(".1a2b3c4d.partial.jpg") shouldBe true
    }
}

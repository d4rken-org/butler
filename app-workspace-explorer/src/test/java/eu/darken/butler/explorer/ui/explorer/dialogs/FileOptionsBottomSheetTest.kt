package eu.darken.butler.explorer.ui.explorer.dialogs

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import eu.darken.butler.common.compose.PreviewWrapper
import eu.darken.butler.common.files.LocalPath
import eu.darken.butler.common.files.MimeInfo
import eu.darken.butler.common.files.SAFPath
import eu.darken.butler.common.files.SmbPath
import eu.darken.butler.common.files.local.LocalPathLookup
import eu.darken.butler.common.files.metadata.FileType
import eu.darken.butler.common.files.saf.SAFPathLookup
import eu.darken.butler.common.files.smb.SmbPathLookup
import eu.darken.butler.explorer.core.engine.ExplorerItem
import eu.darken.butler.explorer.ui.explorer.actions.ExplorerActionBarItem
import eu.darken.butler.workspace.ui.modal.PaneLayerHost
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.Test
import org.robolectric.annotation.Config
import testhelpers.ComposeTest
import testhelpers.TestApplication
import kotlin.time.Clock
import kotlin.uuid.Uuid
import eu.darken.butler.common.R as CommonR

/**
 * The sheet anchors to the bottom of its pane, so the root has to be tall enough to hold every row -
 * a touch below the root lands on nothing while still reporting success.
 */
@Config(application = TestApplication::class, sdk = [34], qualifiers = "w400dp-h1600dp")
class FileOptionsBottomSheetTest : ComposeTest() {

    private val localFile = ExplorerItem.RegularFile(
        lookup = LocalPathLookup(
            lookedUp = LocalPath.build("/storage/emulated/0/Documents/notes.txt"),
            fileType = FileType.FILE,
            size = 128L,
            modifiedAt = null,
        ),
        mimeType = MimeInfo("text/plain"),
    )

    private val networkFile = ExplorerItem.RegularFile(
        lookup = SmbPathLookup(
            lookedUp = SmbPath(Uuid.parse("11111111-2222-3333-4444-555555555555"), listOf("notes.txt")),
            fileType = FileType.FILE,
            size = 128L,
            modifiedAt = null,
        ),
        mimeType = MimeInfo("text/plain"),
    )

    private val safFile = ExplorerItem.RegularFile(
        lookup = SAFPathLookup(
            lookedUp = SAFPath.build(
                "content://com.android.externalstorage.documents/tree/primary%3A",
                "Documents",
                "notes.txt",
            ),
            fileType = FileType.FILE,
            size = 128L,
            modifiedAt = null,
        ),
        mimeType = MimeInfo("text/plain"),
    )

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val notTextWarning: String
        get() = context.getString(CommonR.string.general_open_in_editor_not_text_warning)

    private var lastAction: ExplorerActionBarItem? = null

    /** Swapping this restages the sheet without a second `setContent` call. */
    private var currentItem by mutableStateOf<ExplorerItem.File>(localFile)

    private fun fileNamed(name: String) = ExplorerItem.RegularFile(
        lookup = LocalPathLookup(
            lookedUp = LocalPath.build("/storage/emulated/0/Download/$name"),
            fileType = FileType.FILE,
            size = 1024L,
            modifiedAt = Clock.System.now(),
        ),
        mimeType = MimeInfo.fromFileName(name),
    )

    private fun setSheetContent(
        item: ExplorerItem.File,
        trashEnabled: Boolean = false,
        openActionsEnabled: Boolean = true,
        isHidden: Boolean? = null,
        isPro: Boolean = true,
    ) {
        currentItem = item
        lastAction = null
        composeTestRule.setContent {
            PreviewWrapper {
                PaneLayerHost(modifier = Modifier.fillMaxSize(), paneFocused = true) {
                    FileOptionsBottomSheet(
                        item = currentItem,
                        trashEnabled = trashEnabled,
                        onDismiss = {},
                        onAction = { lastAction = it },
                        openActionsEnabled = openActionsEnabled,
                        isHidden = isHidden,
                        isPro = isPro,
                    )
                }
            }
        }
    }

    private fun countOf(text: String): Int =
        composeTestRule.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    private fun describedCount(description: String): Int =
        composeTestRule.onAllNodes(hasContentDescription(description)).fetchSemanticsNodes().size

    @Test
    fun `a local file can be shared and opened with another app`() {
        setSheetContent(localFile)

        countOf("Open with") shouldBe 1
        countOf("Share") shouldBe 1
    }

    /** Both hand a URI to another app, which a file on a server has none of. */
    @Test
    fun `a file on network storage offers neither sharing nor opening with another app`() {
        setSheetContent(networkFile)

        countOf("Open with") shouldBe 0
        countOf("Share") shouldBe 0
        // The actions that work on it are untouched
        countOf("Copy") shouldBe 1
    }

    /** A SAF grant we were given cannot be passed on, so neither hand-off can work on one. */
    @Test
    fun `a file behind a storage grant offers neither sharing nor opening with another app`() {
        setSheetContent(safFile)

        countOf("Open with") shouldBe 0
        countOf("Share") shouldBe 0
        countOf("Copy") shouldBe 1
    }

    @Test
    fun `a local file offers the trash while it is enabled`() {
        setSheetContent(localFile, trashEnabled = true)

        countOf("Move to Trash") shouldBe 1
        countOf("Delete") shouldBe 0
    }

    /** The trash only holds local files, so deleting a file on a server is permanent. */
    @Test
    fun `a file on network storage is deleted rather than trashed`() {
        setSheetContent(networkFile, trashEnabled = true)

        countOf("Move to Trash") shouldBe 0
        countOf("Delete") shouldBe 1
    }

    @Test
    fun `install is offered for every installable format`() {
        setSheetContent(fileNamed("app.apk"), trashEnabled = true)

        listOf("app.apk", "app.apks", "app.xapk", "app.apkm").forEach { name ->
            lastAction = null
            currentItem = fileNamed(name)
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithText("Install").performScrollTo().assertIsDisplayed()
            composeTestRule.onNodeWithText("Install").performClick()

            lastAction.shouldBeInstanceOf<ExplorerActionBarItem.File.Install>()
        }
    }

    @Test
    fun `install sits above open`() {
        setSheetContent(fileNamed("app.apk"), trashEnabled = true)

        val install = composeTestRule.onNodeWithText("Install").performScrollTo().getUnclippedBoundsInRoot()
        val open = composeTestRule.onNodeWithText("Open").performScrollTo().getUnclippedBoundsInRoot()

        (install.top.value < open.top.value) shouldBe true
    }

    @Test
    fun `install sits above extract for a bundle`() {
        setSheetContent(fileNamed("app.xapk"), trashEnabled = true)

        val install = composeTestRule.onNodeWithText("Install").performScrollTo().getUnclippedBoundsInRoot()
        val extract = composeTestRule.onNodeWithText("Extract").performScrollTo().getUnclippedBoundsInRoot()

        (install.top.value < extract.top.value) shouldBe true
    }

    @Test
    fun `install is not offered for other files`() {
        setSheetContent(fileNamed("notes.txt"), trashEnabled = true)

        countOf("Install") shouldBe 0
    }

    @Test
    fun `install is suppressed inside a picker`() {
        setSheetContent(fileNamed("app.apk"), trashEnabled = true, openActionsEnabled = false)

        countOf("Install") shouldBe 0
    }

    @Test
    fun `a yaml file can be opened in the editor`() {
        setSheetContent(fileNamed("notes.yaml"))

        composeTestRule.onNodeWithText("Open in editor").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Open in editor").performClick()

        lastAction.shouldBeInstanceOf<ExplorerActionBarItem.File.OpenInEditor>()
    }

    @Test
    fun `a yaml file is described as plain text`() {
        setSheetContent(fileNamed("notes.yaml"))

        countOf("Plain text") shouldBe 1
        countOf("Unknown type") shouldBe 0
    }

    @Test
    fun `a binary file is offered to the editor with a warning`() {
        setSheetContent(fileNamed("blob.bin"))

        countOf(notTextWarning) shouldBe 1
        countOf("Edit in a new tab") shouldBe 0
        composeTestRule.onNodeWithText("Open in editor").performScrollTo().performClick()

        lastAction.shouldBeInstanceOf<ExplorerActionBarItem.File.OpenInEditor>()
            .item.path shouldBe fileNamed("blob.bin").path
    }

    @Test
    fun `a text file is offered to the editor without a warning`() {
        setSheetContent(fileNamed("notes.yaml"))

        countOf("Edit in a new tab") shouldBe 1
        countOf(notTextWarning) shouldBe 0
    }

    @Test
    fun `the editor is suppressed inside a picker`() {
        setSheetContent(fileNamed("blob.bin"), openActionsEnabled = false)

        countOf("Open in editor") shouldBe 0
        countOf(notTextWarning) shouldBe 0
    }

    @Test
    fun `a file not on the hide list offers Hide`() {
        setSheetContent(localFile, isHidden = false)

        countOf("Unhide") shouldBe 0
        composeTestRule.onNodeWithText("Hide").performScrollTo().performClick()

        lastAction.shouldBeInstanceOf<ExplorerActionBarItem.Common.HidePaths>()
            .items shouldBe listOf(localFile.path)
    }

    @Test
    fun `a file on the hide list offers Unhide`() {
        setSheetContent(localFile, isHidden = true)

        countOf("Hide") shouldBe 0
        composeTestRule.onNodeWithText("Unhide").performScrollTo().performClick()

        lastAction.shouldBeInstanceOf<ExplorerActionBarItem.Common.UnhidePaths>()
            .items shouldBe listOf(localFile.path)
    }

    @Test
    fun `neither Hide nor Unhide is offered when the host does not offer them`() {
        setSheetContent(localFile, isHidden = null)

        countOf("Hide") shouldBe 0
        countOf("Unhide") shouldBe 0
    }

    /** The Pro chip announces the flavor-specific badge label; its presence is what matters. */
    @Test
    fun `Hide carries the upgrade marker for a free user only`() {
        val marker = context.getString(
            CommonR.string.common_requires_upgrade_description,
            context.getString(CommonR.string.common_upgrade_badge_label),
        )

        setSheetContent(localFile, isHidden = false, isPro = false)
        describedCount(marker) shouldBe 1
    }

    @Test
    fun `Hide carries no upgrade marker for a Pro user`() {
        val marker = context.getString(
            CommonR.string.common_requires_upgrade_description,
            context.getString(CommonR.string.common_upgrade_badge_label),
        )

        setSheetContent(localFile, isHidden = false, isPro = true)
        describedCount(marker) shouldBe 0
    }

    @Test
    fun `Unhide carries no upgrade marker for a free user`() {
        val marker = context.getString(
            CommonR.string.common_requires_upgrade_description,
            context.getString(CommonR.string.common_upgrade_badge_label),
        )

        setSheetContent(localFile, isHidden = true, isPro = false)
        describedCount(marker) shouldBe 0
    }
}

package eu.darken.butler.explorer.ui.explorer

import android.content.Context
import eu.darken.butler.common.files.smb.SmbConnectionTester
import eu.darken.butler.common.files.smb.SmbShareListingUnavailableException
import eu.darken.butler.common.files.smb.credentials.SmbCredential
import eu.darken.butler.common.files.smb.credentials.SmbCredentialUnavailableException
import eu.darken.butler.common.files.smb.credentials.SmbCredentialStore
import eu.darken.butler.common.files.smb.location.SmbLocation
import eu.darken.butler.common.files.smb.location.SmbLocationManager
import eu.darken.butler.explorer.R
import eu.darken.butler.explorer.core.ExplorerNavigation
import eu.darken.butler.explorer.core.ExplorerWorkspace
import eu.darken.butler.explorer.ui.explorer.dialogs.ExplorerDialogState
import eu.darken.butler.explorer.ui.explorer.dialogs.SmbLocationFormInput
import eu.darken.entitlement.Entitlement
import eu.darken.entitlement.ProBasis
import eu.darken.entitlement.ProDisplay
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import testhelpers.entitlement.TestEntitlement
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid
import eu.darken.butler.common.io.R as IoR

class ExplorerSmbLocationControllerTest : BaseTest() {

    private val locationId = Uuid.parse("11111111-2222-3333-4444-555555555555")

    private fun location(label: String?) = SmbLocation(
        id = locationId,
        label = label,
        host = "nas.local",
        share = "media",
        authType = SmbLocation.AuthType.PASSWORD,
        rememberCredential = true,
        credentialVersion = 1,
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    private fun dialogs() = ExplorerDialogController(
        filterState = { mockk() },
        useRegexPatterns = { false },
        clearSelection = {},
        tag = "test",
    )

    /** Pro through grace: the lookup failed, a recent confirmation still counts. */
    private val graceView = TestEntitlement.proView().copy(
        entitlement = Entitlement.Pro(ProBasis.Grace(untilMs = Long.MAX_VALUE)),
    )

    private var upgrades = 0
    private val workspace = mockk<ExplorerWorkspace>().apply { coEvery { navigate(any()) } just Runs }

    private fun CoroutineScope.controller(
        locationManager: SmbLocationManager,
        dialogs: ExplorerDialogController,
        credentialStore: SmbCredentialStore = mockk(relaxed = true),
        proDisplay: ProDisplay = TestEntitlement.display(pro = true),
        connectionTester: SmbConnectionTester = mockk(relaxed = true),
        upgradeHintTimeout: Duration = ExplorerSmbLocationController.UPGRADE_HINT_TIMEOUT,
    ) = ExplorerSmbLocationController(
        locationManager = locationManager,
        credentialStore = credentialStore,
        connectionTester = connectionTester,
        proDisplay = proDisplay,
        navToUpgrade = { upgrades++ },
        dialogs = dialogs,
        workspace = { workspace },
        currentLocation = { null },
        clearSelection = {},
        doLaunch = { block -> launch { block() } },
        tag = "test",
        upgradeHintTimeout = { upgradeHintTimeout },
    )

    private val guestInput = SmbLocationFormInput(
        label = "",
        host = "nas.local",
        port = "445",
        share = "media",
        basePath = "",
        authType = SmbLocation.AuthType.GUEST,
        username = "",
        domain = "",
        password = "",
        rememberCredential = true,
    )

    private fun savingLocationManager() = mockk<SmbLocationManager>().apply {
        coEvery {
            create(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns location("NAS")
    }

    @Test
    fun `a free user gets the add form`() = runTest {
        val dialogs = dialogs()

        controller(mockk(), dialogs, proDisplay = TestEntitlement.display(pro = false)).showAddForm()
        advanceUntilIdle()

        upgrades shouldBe 0
        dialogs.current().shouldBeInstanceOf<ExplorerDialogState.SmbLocationForm>()
    }

    @Test
    fun `a free user gets the edit form`() = runTest {
        val locationManager = mockk<SmbLocationManager>().apply {
            coEvery { get(locationId) } returns location("NAS")
        }
        val dialogs = dialogs()

        controller(locationManager, dialogs, proDisplay = TestEntitlement.display(pro = false)).showEditForm(locationId)
        advanceUntilIdle()

        upgrades shouldBe 0
        dialogs.current().shouldBeInstanceOf<ExplorerDialogState.SmbLocationForm>()
    }

    /** Saving is free, browsing is not: the location is stored and the user is told why it stays shut. */
    @Test
    fun `a free user saves a location and gets the upgrade hint`() = runTest {
        val locationManager = savingLocationManager()
        val dialogs = dialogs()
        val controller = controller(locationManager, dialogs, proDisplay = TestEntitlement.display(pro = false))
        controller.showAddForm()

        controller.onFormSubmit(guestInput)
        runCurrent()

        coVerify(exactly = 1) {
            locationManager.create(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        }
        dialogs.current() shouldBe ExplorerDialogState.None
        controller.upgradeHint.value?.reason shouldBe SmbUpgradeHint.Reason.SAVED
        upgrades shouldBe 0
    }

    @Test
    fun `a pro user saves a location without the upgrade hint`() = runTest {
        val locationManager = savingLocationManager()
        val dialogs = dialogs()
        val controller = controller(locationManager, dialogs)
        controller.showAddForm()

        controller.onFormSubmit(guestInput)
        runCurrent()

        coVerify(exactly = 1) {
            locationManager.create(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        }
        coVerify(exactly = 1) { workspace.navigate(ExplorerNavigation.Refresh) }
        dialogs.current() shouldBe ExplorerDialogState.None
        controller.upgradeHint.value shouldBe null
    }

    /** A paying user whose billing is still connecting must neither wait for it nor be told to upgrade. */
    @Test
    fun `saving while billing connects refreshes right away and shows no hint`() = runTest {
        val proDisplay = TestEntitlement.display(TestEntitlement.loadingView())
        val controller = controller(savingLocationManager(), dialogs(), proDisplay = proDisplay)
        controller.showAddForm()

        controller.onFormSubmit(guestInput)
        runCurrent()

        coVerify(exactly = 1) { workspace.navigate(ExplorerNavigation.Refresh) }
        controller.upgradeHint.value shouldBe null
    }

    /** Answered but with an unreadable history (e.g. a FOSS record that failed to read): not a decided free user. */
    @Test
    fun `saving while the Pro history is unknown shows no hint`() = runTest {
        val proDisplay = TestEntitlement.display(TestEntitlement.freeView().copy(historyKnown = false))
        val controller = controller(savingLocationManager(), dialogs(), proDisplay = proDisplay)
        controller.showAddForm()

        controller.onFormSubmit(guestInput)
        runCurrent()

        controller.upgradeHint.value shouldBe null
    }

    @Test
    fun `saving after a failed lookup within Pro grace shows no hint`() = runTest {
        val proDisplay = TestEntitlement.display(graceView)
        val controller = controller(savingLocationManager(), dialogs(), proDisplay = proDisplay)
        controller.showAddForm()

        controller.onFormSubmit(guestInput)
        runCurrent()

        controller.upgradeHint.value shouldBe null
    }

    @Test
    fun `the upgrade hint goes away on its own`() = runTest {
        val controller = controller(mockk(), dialogs(), proDisplay = TestEntitlement.display(pro = false))

        controller.showUpgradeHint(SmbUpgradeHint.Reason.LOCKED)
        advanceTimeBy(ExplorerSmbLocationController.UPGRADE_HINT_TIMEOUT + 1.seconds)

        controller.upgradeHint.value shouldBe null
    }

    @Test
    fun `the hint stays for as long as the accessibility settings ask`() = runTest {
        val controller = controller(mockk(), dialogs(), upgradeHintTimeout = 20.seconds)

        controller.showUpgradeHint(SmbUpgradeHint.Reason.LOCKED)
        advanceTimeBy(ExplorerSmbLocationController.UPGRADE_HINT_TIMEOUT + 1.seconds)

        controller.upgradeHint.value?.reason shouldBe SmbUpgradeHint.Reason.LOCKED
    }

    @Test
    fun `an earlier hint's timeout does not close a newer hint`() = runTest {
        val controller = controller(mockk(), dialogs())

        controller.showUpgradeHint(SmbUpgradeHint.Reason.SAVED)
        advanceTimeBy(ExplorerSmbLocationController.UPGRADE_HINT_TIMEOUT - 1.seconds)
        controller.showUpgradeHint(SmbUpgradeHint.Reason.LOCKED)
        advanceTimeBy(2.seconds)

        controller.upgradeHint.value?.reason shouldBe SmbUpgradeHint.Reason.LOCKED
    }

    @Test
    fun `upgrading from the hint closes it and opens the upgrade screen`() = runTest {
        val controller = controller(mockk(), dialogs(), proDisplay = TestEntitlement.display(pro = false))
        controller.showUpgradeHint(SmbUpgradeHint.Reason.LOCKED)

        controller.onUpgradeHintAction()

        controller.upgradeHint.value shouldBe null
        upgrades shouldBe 1
    }

    @Test
    fun `a form closed during the connection test is not saved`() = runTest {
        val locationManager = savingLocationManager()
        val dialogs = dialogs()
        val tester = mockk<SmbConnectionTester>().apply {
            coEvery { test(any(), any(), any(), any(), any(), any()) } coAnswers { dialogs.dismiss() }
        }
        val controller = controller(locationManager, dialogs, connectionTester = tester)
        controller.showAddForm()

        controller.onFormSubmit(guestInput)
        runCurrent()

        coVerify(exactly = 0) {
            locationManager.create(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        }
        dialogs.current() shouldBe ExplorerDialogState.None
    }

    private val resourceContext = mockk<Context>().apply {
        every { getString(any()) } answers { "string:${firstArg<Int>()}" }
        every { getString(any(), *anyVararg()) } answers { "string:${firstArg<Int>()}" }
    }

    private fun serverEntry() = location("NAS").copy(share = null, authType = SmbLocation.AuthType.GUEST)

    @Test
    fun `a new location without a share lists the shares and saves a server entry`() = runTest {
        val locationManager = savingLocationManager()
        val tester = mockk<SmbConnectionTester>(relaxed = true)
        val dialogs = dialogs()
        val controller = controller(locationManager, dialogs, connectionTester = tester)
        controller.showAddForm()

        controller.onFormSubmit(guestInput.copy(share = ""))
        runCurrent()

        coVerify(exactly = 1) { tester.test("nas.local", 445, null, null, any(), null) }
        coVerify(exactly = 1) {
            locationManager.create(any(), "nas.local", 445, null, emptyList(), any(), any(), any(), any(), any())
        }
        dialogs.current() shouldBe ExplorerDialogState.None
    }

    @Test
    fun `a server that refuses to list its shares shows why and saves nothing`() = runTest {
        val locationManager = savingLocationManager()
        val tester = mockk<SmbConnectionTester>().apply {
            coEvery { test(any(), any(), any(), any(), any(), any()) } throws
                SmbShareListingUnavailableException("nas.local")
        }
        val dialogs = dialogs()
        val controller = controller(locationManager, dialogs, connectionTester = tester)
        controller.showAddForm()

        controller.onFormSubmit(guestInput.copy(share = ""))
        runCurrent()

        coVerify(exactly = 0) {
            locationManager.create(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        }
        val form = dialogs.current().shouldBeInstanceOf<ExplorerDialogState.SmbLocationForm>()
        form.isTesting shouldBe false
        form.error!!.get(resourceContext) shouldContain
            "string:${IoR.string.smb_error_share_listing_unavailable_description}"
    }

    @Test
    fun `editing a server entry keeps it one`() = runTest {
        val locationManager = mockk<SmbLocationManager>().apply {
            coEvery {
                update(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } returns serverEntry()
        }
        val tester = mockk<SmbConnectionTester>(relaxed = true)
        val dialogs = dialogs().apply { show(ExplorerDialogState.SmbLocationForm(existing = serverEntry())) }
        val controller = controller(locationManager, dialogs, connectionTester = tester)

        controller.onFormSubmit(guestInput.copy(share = "", label = "Basement"))
        runCurrent()

        coVerify(exactly = 1) { tester.test("nas.local", 445, null, null, any(), null) }
        coVerify(exactly = 1) {
            locationManager.update(
                locationId, "Basement", "nas.local", 445, null, emptyList(), any(), any(), any(), any(), any(),
            )
        }
        dialogs.current() shouldBe ExplorerDialogState.None
    }

    @Test
    fun `editing a server entry with a share turns it into a share location`() = runTest {
        val locationManager = mockk<SmbLocationManager>().apply {
            coEvery {
                update(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } returns location("NAS")
        }
        val tester = mockk<SmbConnectionTester>(relaxed = true)
        val dialogs = dialogs().apply { show(ExplorerDialogState.SmbLocationForm(existing = serverEntry())) }
        val controller = controller(locationManager, dialogs, connectionTester = tester)

        controller.onFormSubmit(guestInput.copy(share = " /media/ ", basePath = "movies"))
        runCurrent()

        coVerify(exactly = 1) { tester.test("nas.local", 445, "media", null, any(), null) }
        coVerify(exactly = 1) {
            locationManager.update(
                locationId, any(), "nas.local", 445, "media", listOf("movies"), any(), any(), any(), any(), any(),
            )
        }
        dialogs.current() shouldBe ExplorerDialogState.None
    }

    @Test
    fun `clearing the share of a share location saves a server entry`() = runTest {
        val locationManager = mockk<SmbLocationManager>().apply {
            coEvery {
                update(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } returns serverEntry()
        }
        val tester = mockk<SmbConnectionTester>(relaxed = true)
        val existing = location("NAS").copy(authType = SmbLocation.AuthType.GUEST)
        val dialogs = dialogs().apply { show(ExplorerDialogState.SmbLocationForm(existing = existing)) }
        val controller = controller(locationManager, dialogs, connectionTester = tester)

        controller.onFormSubmit(guestInput.copy(share = " "))
        runCurrent()

        coVerify(exactly = 1) { tester.test("nas.local", 445, null, null, any(), null) }
        coVerify(exactly = 1) {
            locationManager.update(
                locationId, any(), "nas.local", 445, null, emptyList(), any(), any(), any(), any(), any(),
            )
        }
        dialogs.current() shouldBe ExplorerDialogState.None
    }

    @Test
    fun `a folder without a share is refused when editing too`() = runTest {
        val locationManager = mockk<SmbLocationManager>()
        val tester = mockk<SmbConnectionTester>(relaxed = true)
        val existing = location("NAS").copy(authType = SmbLocation.AuthType.GUEST)
        val dialogs = dialogs().apply { show(ExplorerDialogState.SmbLocationForm(existing = existing)) }
        val controller = controller(locationManager, dialogs, connectionTester = tester)

        controller.onFormSubmit(guestInput.copy(share = "", basePath = "movies"))
        runCurrent()

        coVerify(exactly = 0) { tester.test(any(), any(), any(), any(), any(), any()) }
        val form = dialogs.current().shouldBeInstanceOf<ExplorerDialogState.SmbLocationForm>()
        form.error!!.get(resourceContext) shouldBe
            "string:${R.string.explorer_network_form_error_base_path_without_share}"
    }

    private fun passwordLocation() = location("NAS").copy(username = "darken")

    private val passwordInput = guestInput.copy(
        authType = SmbLocation.AuthType.PASSWORD,
        username = "darken",
    )

    private val createdPasswords = mutableListOf<String?>()
    private val testedPasswords = mutableListOf<String?>()

    private fun recordingLocationManager() = mockk<SmbLocationManager>().apply {
        coEvery {
            create(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            createdPasswords.add(arg<CharArray?>(9)?.concatToString())
            location("Photos")
        }
    }

    private fun recordingTester() = mockk<SmbConnectionTester>().apply {
        coEvery { test(any(), any(), any(), any(), any(), any()) } coAnswers {
            testedPasswords.add(arg<CharArray?>(5)?.concatToString())
        }
    }

    private fun SmbLocationManager.verifyOriginalUntouched() {
        coVerify(exactly = 0) { update(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { delete(any()) }
    }

    @Test
    fun `adding an edited form as new tests and creates it with the stored password`() = runTest {
        val existing = passwordLocation()
        val credential = SmbCredential("darken", null, "saved-password".toCharArray())
        val store = mockk<SmbCredentialStore>().apply { coEvery { resolve(existing) } returns credential }
        val locationManager = recordingLocationManager()
        val tester = recordingTester()
        val dialogs = dialogs().apply { show(ExplorerDialogState.SmbLocationForm(existing = existing)) }
        val controller = controller(
            locationManager,
            dialogs,
            credentialStore = store,
            connectionTester = tester,
            proDisplay = TestEntitlement.display(pro = false),
        )

        controller.onFormSubmitAsNew(passwordInput.copy(label = " Photos ", share = "photos", basePath = "2024"))
        runCurrent()

        coVerify(exactly = 1) { tester.test("nas.local", 445, "photos", "darken", any(), any()) }
        testedPasswords shouldBe listOf("saved-password")
        coVerify(exactly = 1) {
            locationManager.create(
                "Photos", "nas.local", 445, "photos", listOf("2024"), any(), "darken",
                SmbLocation.AuthType.PASSWORD, true, any(),
            )
        }
        createdPasswords shouldBe listOf("saved-password")
        credential.password.all { it == Char(0) } shouldBe true
        locationManager.verifyOriginalUntouched()
        dialogs.current() shouldBe ExplorerDialogState.None
        coVerify(exactly = 1) { workspace.navigate(ExplorerNavigation.Refresh) }
        controller.upgradeHint.value?.reason shouldBe SmbUpgradeHint.Reason.SAVED
    }

    @Test
    fun `adding as new uses a typed password instead of the stored one`() = runTest {
        val store = mockk<SmbCredentialStore>()
        val locationManager = recordingLocationManager()
        val dialogs = dialogs().apply { show(ExplorerDialogState.SmbLocationForm(existing = passwordLocation())) }
        val controller = controller(
            locationManager,
            dialogs,
            credentialStore = store,
            connectionTester = recordingTester(),
        )

        controller.onFormSubmitAsNew(passwordInput.copy(share = "photos", password = "typed-password"))
        runCurrent()

        testedPasswords shouldBe listOf("typed-password")
        createdPasswords shouldBe listOf("typed-password")
        coVerify(exactly = 0) { store.resolve(any()) }
        locationManager.verifyOriginalUntouched()
        dialogs.current() shouldBe ExplorerDialogState.None
    }

    @Test
    fun `adding as new with an unusable stored password shows the error and saves nothing`() = runTest {
        val existing = passwordLocation()
        val store = mockk<SmbCredentialStore>().apply {
            coEvery { resolve(existing) } throws SmbCredentialUnavailableException(locationId, "Missing")
        }
        val locationManager = recordingLocationManager()
        val tester = recordingTester()
        val dialogs = dialogs().apply { show(ExplorerDialogState.SmbLocationForm(existing = existing)) }
        val controller = controller(locationManager, dialogs, credentialStore = store, connectionTester = tester)

        controller.onFormSubmitAsNew(passwordInput.copy(share = "photos"))
        runCurrent()

        testedPasswords shouldBe emptyList()
        createdPasswords shouldBe emptyList()
        val form = dialogs.current().shouldBeInstanceOf<ExplorerDialogState.SmbLocationForm>()
        form.isTesting shouldBe false
        (form.error != null) shouldBe true
    }

    @Test
    fun `the edit form opens with what is stored now, not what the row was drawn from`() = runTest {
        val locationManager = mockk<SmbLocationManager>().apply {
            coEvery { get(locationId) } returns location("Basement NAS")
        }
        val dialogs = dialogs()

        controller(locationManager, dialogs).showEditForm(locationId)
        advanceUntilIdle()

        val form = dialogs.current().shouldBeInstanceOf<ExplorerDialogState.SmbLocationForm>()
        form.existing?.label shouldBe "Basement NAS"
    }

    @Test
    fun `no form opens for a location that is gone`() = runTest {
        val locationManager = mockk<SmbLocationManager>().apply {
            coEvery { get(locationId) } returns null
        }
        val dialogs = dialogs()

        controller(locationManager, dialogs).showEditForm(locationId)
        advanceUntilIdle()

        dialogs.current() shouldBe ExplorerDialogState.None
    }

    @Test
    fun `revealing resolves the saved credential and wipes its copy`() = runTest {
        val form = ExplorerDialogState.SmbLocationForm(existing = location("NAS"))
        val dialogs = dialogs().apply { show(form) }
        val credential = SmbCredential("darken", null, "saved-password".toCharArray())
        val store = mockk<SmbCredentialStore>().apply {
            coEvery { resolve(form.existing!!) } returns credential
        }

        val revealed = controller(mockk(), dialogs, store).revealPassword(form)

        revealed?.value shouldBe "saved-password"
        revealed.toString().contains("saved-password") shouldBe false
        credential.password.all { it == Char(0) } shouldBe true
    }

    @Test
    fun `unavailable credentials show an error and keep the form editable`() = runTest {
        val form = ExplorerDialogState.SmbLocationForm(existing = location("NAS"))
        val dialogs = dialogs().apply { show(form) }
        val store = mockk<SmbCredentialStore>().apply {
            coEvery { resolve(any()) } throws SmbCredentialUnavailableException(locationId, "Missing")
        }

        controller(mockk(), dialogs, store).revealPassword(form) shouldBe null

        val current = dialogs.current().shouldBeInstanceOf<ExplorerDialogState.SmbLocationForm>()
        current.existing shouldBe form.existing
        (current.error != null) shouldBe true
        current.isTesting shouldBe false
    }

    @Test
    fun `an equal but different form instance cannot resolve credentials`() = runTest {
        val form = ExplorerDialogState.SmbLocationForm(existing = location("NAS"))
        val dialogs = dialogs().apply { show(form.copy()) }
        val store = mockk<SmbCredentialStore>()

        controller(mockk(), dialogs, store).revealPassword(form) shouldBe null

        coVerify(exactly = 0) { store.resolve(any()) }
    }

    @Test
    fun `a dismissed form cannot resolve credentials`() = runTest {
        val form = ExplorerDialogState.SmbLocationForm(existing = location("NAS"))
        val dialogs = dialogs().apply {
            show(form)
            dismiss()
        }
        val store = mockk<SmbCredentialStore>()

        controller(mockk(), dialogs, store).revealPassword(form) shouldBe null

        coVerify(exactly = 0) { store.resolve(any()) }
    }

    @Test
    fun `cancelling a reveal propagates without showing an error`() = runTest {
        val form = ExplorerDialogState.SmbLocationForm(existing = location("NAS"))
        val dialogs = dialogs().apply { show(form) }
        val store = mockk<SmbCredentialStore>().apply {
            coEvery { resolve(any()) } throws CancellationException("Dismissed")
        }

        var cancelled = false
        try {
            controller(mockk(), dialogs, store).revealPassword(form)
        } catch (_: CancellationException) {
            cancelled = true
        }

        cancelled shouldBe true
        dialogs.current() shouldBe form
    }
}

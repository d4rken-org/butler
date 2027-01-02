package eu.darken.butler.upgrade.core.billing.work

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.work.BackoffPolicy
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import eu.darken.entitlement.play.testing.AckWorkFixture
import io.kotest.matchers.shouldBe
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelpers.BaseTest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * After a rollback, the release before the entitlement library runs the work this release enqueued. The requests come
 * from the library's own scheduler ([AckWorkFixture]); the worker that runs them is the old release's code
 * ([LegacyPurchaseAckWorker]), resolved from the class name the request persists, as WorkManager would.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PurchaseAckRollbackCompatTest : BaseTest() {

    private lateinit var context: Context
    private lateinit var workManager: WorkManager

    private var sweepAnswer = LegacyPurchaseAckWorker.AckSweepResult.COMPLETE
    private val sweeps = AtomicInteger()
    private val createdFor = CopyOnWriteArrayList<String>()

    // What the old release's HiltWorkerFactory did: look the persisted class name up, nothing else.
    private val legacyFactory = object : WorkerFactory() {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters,
        ): ListenableWorker {
            createdFor += workerClassName
            check(workerClassName == WORKER_FQCN) { "The old release has no worker named $workerClassName" }
            return LegacyPurchaseAckWorker(appContext, workerParameters) {
                sweeps.incrementAndGet()
                sweepAnswer
            }
        }
    }

    private val fixture = AckWorkFixture(PurchaseAckWorker::class.java, PACKAGE_NAME)

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setMinimumLoggingLevel(Log.DEBUG)
                .setExecutor(SynchronousExecutor())
                .setWorkerFactory(legacyFactory)
                .build(),
        )
        workManager = WorkManager.getInstance(context)
    }

    private fun run(work: AckWorkFixture.OneTime): WorkInfo {
        workManager.enqueueUniqueWork(work.uniqueName, work.policy, work.request).result.get()
        val driver = WorkManagerTestInitHelper.getTestDriver(context)!!
        driver.setAllConstraintsMet(work.request.id)
        driver.setInitialDelayMet(work.request.id)
        return awaitRun(work.request.id)
    }

    // RUNNING already counts the attempt: only a committed result (finished, or re-enqueued for a retry) settles a run.
    private fun WorkInfo.isSettled() = state.isFinished || (state == WorkInfo.State.ENQUEUED && runAttemptCount > 0)

    // CoroutineWorker finishes on its own dispatcher, so the state settles shortly after the driver call.
    private fun awaitRun(id: UUID): WorkInfo {
        val deadline = System.currentTimeMillis() + 10_000
        while (true) {
            val info = workManager.getWorkInfoById(id).get()!!
            if (createdFor.isNotEmpty() && info.isSettled()) return info
            check(System.currentTimeMillis() < deadline) { "Work $id didn't run: $info" }
            Thread.sleep(20)
        }
    }

    @Test
    fun `the library's launch watch runs on the old worker`() {
        val work = fixture.launchWatch()

        run(work).state shouldBe WorkInfo.State.SUCCEEDED
        createdFor shouldBe listOf(WORKER_FQCN)
        sweeps.get() shouldBe 1
    }

    @Test
    fun `the library's rescue runs on the old worker, and a retry stays enqueued`() {
        sweepAnswer = LegacyPurchaseAckWorker.AckSweepResult.RETRY
        val work = fixture.rescue(System.currentTimeMillis() + DAY_MS)

        val info = run(work)

        info.state shouldBe WorkInfo.State.ENQUEUED
        info.runAttemptCount shouldBe 1
        sweeps.get() shouldBe 1
    }

    @Test
    fun `the old worker reads the library's deadline`() {
        // A deadline the old code sees as passed: it fails without sweeping, so it read the library's key and value.
        val now = System.currentTimeMillis()
        val work = AckWorkFixture(PurchaseAckWorker::class.java, PACKAGE_NAME, clock = { now - 2 * DAY_MS })
            .rescue(now - DAY_MS)

        work.request.workSpec.input.getLong(LegacyPurchaseAckWorker.KEY_EXPIRES_AT, 0L) shouldBe now - DAY_MS
        run(work).state shouldBe WorkInfo.State.FAILED
        sweeps.get() shouldBe 0
    }

    @Test
    fun `the library builds the requests the old scheduler built`() {
        val launch = fixture.launchWatch()
        launch.uniqueName shouldBe "eu.darken.butler.gplay.purchase-ack.launch.v1"
        launch.policy shouldBe ExistingWorkPolicy.REPLACE

        val rescue = fixture.rescue(System.currentTimeMillis() + DAY_MS)
        rescue.uniqueName shouldBe "eu.darken.butler.gplay.purchase-ack.rescue.v1"
        rescue.policy shouldBe ExistingWorkPolicy.KEEP

        for ((work, delayMs) in listOf(launch to 30 * 60 * 1000L, rescue to 60 * 1000L)) {
            val spec = work.request.workSpec
            spec.workerClassName shouldBe WORKER_FQCN
            spec.initialDelay shouldBe delayMs
            spec.constraints.requiredNetworkType shouldBe NetworkType.CONNECTED
            spec.backoffPolicy shouldBe BackoffPolicy.EXPONENTIAL
            spec.backoffDelayDuration shouldBe 30 * 60 * 1000L
        }
    }

    companion object {
        private const val WORKER_FQCN = "eu.darken.butler.upgrade.core.billing.work.PurchaseAckWorker"
        private const val PACKAGE_NAME = "eu.darken.butler"
        private const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}

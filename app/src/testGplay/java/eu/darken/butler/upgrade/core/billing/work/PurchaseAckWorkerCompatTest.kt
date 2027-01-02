package eu.darken.butler.upgrade.core.billing.work

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.work.BackoffPolicy
import androidx.work.Configuration
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import dagger.multibindings.StringKey
import eu.darken.butler.upgrade.core.FakePlayBilling
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelpers.BaseTest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Work enqueued by the releases before the entitlement library must run on the library's worker shim. The requests
 * below are the ones those releases enqueued; the literals are spelled out here,
 * not shared with production code, so a rename fails this test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PurchaseAckWorkerCompatTest : BaseTest() {

    private lateinit var context: Context
    private val billing = FakePlayBilling()
    private val createdFor = CopyOnWriteArrayList<String>()

    // Resolves only the historical class name: a request persisted under any other name fails the test.
    private val factory = object : WorkerFactory() {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters,
        ): ListenableWorker {
            createdFor += workerClassName
            check(workerClassName == WORKER_FQCN) { "Unexpected worker class $workerClassName" }
            return PurchaseAckWorker(appContext, workerParameters, billing)
        }
    }

    private lateinit var workManager: WorkManager

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setMinimumLoggingLevel(Log.DEBUG)
                .setExecutor(SynchronousExecutor())
                .setWorkerFactory(factory)
                .build(),
        )
        workManager = WorkManager.getInstance(context)
    }

    @Suppress("UNCHECKED_CAST")
    private fun legacyRequest(expiresAt: Long, initialDelayMs: Long): OneTimeWorkRequest =
        OneTimeWorkRequest.Builder(Class.forName(WORKER_FQCN) as Class<out ListenableWorker>)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, LEGACY_BACKOFF_DELAY_MS, TimeUnit.MILLISECONDS)
            .setInputData(Data.Builder().putLong(LEGACY_KEY_EXPIRES_AT, expiresAt).build())
            .build()

    private fun enqueueAndRun(name: String, policy: ExistingWorkPolicy, request: OneTimeWorkRequest): WorkInfo {
        workManager.enqueueUniqueWork(name, policy, request).result.get()
        val driver = WorkManagerTestInitHelper.getTestDriver(context)!!
        driver.setAllConstraintsMet(request.id)
        driver.setInitialDelayMet(request.id)
        return awaitRun(request.id)
    }

    // RUNNING already counts the attempt: only a committed result (finished, or re-enqueued for a retry) settles a run.
    private fun WorkInfo.isSettled() = state.isFinished || (state == WorkInfo.State.ENQUEUED && runAttemptCount > 0)

    // CoroutineWorker finishes on its own dispatcher, so the state settles shortly after the driver call.
    private fun awaitRun(id: UUID): WorkInfo {
        val deadline = System.currentTimeMillis() + 10_000
        while (true) {
            val info = workManager.getWorkInfoById(id).get()!!
            val ran = synchronized(billing.ackRuns) { billing.ackRuns.isNotEmpty() }
            if (ran && info.isSettled()) return info
            check(System.currentTimeMillis() < deadline) { "Work $id didn't run: $info" }
            Thread.sleep(20)
        }
    }

    @Test
    fun `an old launch-watch request runs the shim with its input intact`() {
        val expiresAt = System.currentTimeMillis() + LEGACY_ACK_DEADLINE_MS
        val request = legacyRequest(expiresAt, LEGACY_LAUNCH_DELAY_MS)

        val info = enqueueAndRun(LEGACY_NAME_LAUNCH, ExistingWorkPolicy.REPLACE, request)

        info.state shouldBe WorkInfo.State.SUCCEEDED
        createdFor shouldBe listOf(WORKER_FQCN)
        val run = billing.ackRuns.single()
        run.inputData.getLong(LEGACY_KEY_EXPIRES_AT, 0L) shouldBe expiresAt
        run.runAttemptCount shouldBe 0
    }

    @Test
    fun `an old rescue request runs the shim, and a retry stays enqueued`() {
        billing.ackWorkAnswer = { ListenableWorker.Result.retry() }
        val expiresAt = System.currentTimeMillis() + LEGACY_ACK_DEADLINE_MS
        val request = legacyRequest(expiresAt, LEGACY_RESCUE_DELAY_MS)

        val info = enqueueAndRun(LEGACY_NAME_RESCUE, ExistingWorkPolicy.KEEP, request)

        info.state shouldBe WorkInfo.State.ENQUEUED
        info.runAttemptCount shouldBe 1
        billing.ackRuns.single().inputData.getLong(LEGACY_KEY_EXPIRES_AT, 0L) shouldBe expiresAt
    }

    @Test
    fun `a permanent failure from the library fails the work`() {
        billing.ackWorkAnswer = { ListenableWorker.Result.failure() }
        val request = legacyRequest(System.currentTimeMillis() + LEGACY_ACK_DEADLINE_MS, LEGACY_RESCUE_DELAY_MS)

        enqueueAndRun(LEGACY_NAME_RESCUE, ExistingWorkPolicy.KEEP, request).state shouldBe WorkInfo.State.FAILED
    }

    @Test
    fun `the persisted request names the historical worker class`() {
        val request = legacyRequest(System.currentTimeMillis() + LEGACY_ACK_DEADLINE_MS, LEGACY_LAUNCH_DELAY_MS)
        request.workSpec.workerClassName shouldBe WORKER_FQCN
        PurchaseAckWorker::class.java.name shouldBe WORKER_FQCN
    }

    @Test
    fun `Hilt registers the shim under the historical class name`() {
        // The key HiltWorkerFactory looks requests up by; a moved or renamed worker changes it.
        val module = Class.forName("${WORKER_FQCN}_HiltModule")
        val keys = module.declaredMethods.mapNotNull { it.getAnnotation(StringKey::class.java)?.value }
        keys shouldBe listOf(WORKER_FQCN)
    }

    @Test
    fun `doWork returns exactly what the library decided`(): Unit = runBlocking {
        val scripted = ListenableWorker.Result.retry()
        billing.ackWorkAnswer = { scripted }
        val input = Data.Builder().putLong(LEGACY_KEY_EXPIRES_AT, 42L).build()

        val worker = TestListenableWorkerBuilder<PurchaseAckWorker>(context)
            .setInputData(input)
            .setRunAttemptCount(3)
            .setWorkerFactory(factory)
            .build()

        worker.doWork() shouldBe scripted
        billing.ackRuns.single() shouldBe FakePlayBilling.AckRun(input, 3)
    }

    companion object {
        private const val WORKER_FQCN = "eu.darken.butler.upgrade.core.billing.work.PurchaseAckWorker"
        private const val LEGACY_KEY_EXPIRES_AT = "purchase.ack.expiresAt"
        private const val LEGACY_NAME_LAUNCH = "eu.darken.butler.gplay.purchase-ack.launch.v1"
        private const val LEGACY_NAME_RESCUE = "eu.darken.butler.gplay.purchase-ack.rescue.v1"
        private const val LEGACY_LAUNCH_DELAY_MS = 30 * 60 * 1000L
        private const val LEGACY_RESCUE_DELAY_MS = 60 * 1000L
        private const val LEGACY_BACKOFF_DELAY_MS = 30 * 60 * 1000L
        private const val LEGACY_ACK_DEADLINE_MS = 3 * 24 * 60 * 60 * 1000L
    }
}

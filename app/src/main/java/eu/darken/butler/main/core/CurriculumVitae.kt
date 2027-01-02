package eu.darken.butler.main.core

import android.content.Context
import android.content.pm.PackageInfo
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.butler.common.BuildConfigWrap
import eu.darken.butler.common.coroutine.AppScope
import eu.darken.butler.common.datastore.createValue
import eu.darken.butler.common.datastore.value
import eu.darken.butler.common.debug.Bugs
import eu.darken.butler.common.debug.logging.Logging.Priority.*
import eu.darken.butler.common.debug.logging.asLog
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.common.getPackageInfo
import eu.darken.entitlement.EntitlementView
import eu.darken.entitlement.ProDisplay
import io.github.z4kn4fein.semver.Version
import io.github.z4kn4fein.semver.VersionFormatException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@Singleton
class CurriculumVitae @Inject constructor(
    @ApplicationContext private val context: Context,
    @AppScope private val appScope: CoroutineScope,
    json: Json,
    // Lazy: dependency cycle, counterpart GplayEntitlementHooks.
    private val proDisplay: Lazy<ProDisplay>,
) {

    private val Context.dataStore by preferencesDataStore(name = "curriculum_vitae")

    private val dataStore: DataStore<Preferences>
        get() = context.dataStore

    private val usPkgInfo: PackageInfo by lazy { context.getPackageInfo() }

    private val _updateHistory = dataStore.createValue("stats.update.history", emptyList<String>(), json)
    private val _installedFirst = dataStore.createValue<Instant?>("stats.install.first", null, json)
    val installedAt: Flow<Instant> = _installedFirst.flow.filterNotNull().filter { it > EPOCH }
    private val _launchedLast = dataStore.createValue<Instant?>("stats.launched.last", null, json)
    private val _launchedCount = dataStore.createValue("stats.launched.count", 0)
    private val _launchedCountBeta = dataStore.createValue("stats.launched.beta.count", 0)

    fun updateAppLaunch() = appScope.launch {
        log(TAG, VERBOSE) { "updateAppLaunch()" }
        try {
            updateInstalledAt()
            updateLaunchTime()
            updateLaunchCount()
            if (BuildConfigWrap.BUILD_TYPE != BuildConfigWrap.BuildType.RELEASE) {
                updateLaunchCountBeta()
            }
            updateVersionHistory()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportStatsFailure("updateAppLaunch()", e)
        }
        // Own coroutine and last, so no launch stat waits for Play to answer.
        launch {
            try {
                val purchasedAt = purchasedAt(proDisplay.get().views, PURCHASE_LOOKUP_TIMEOUT)
                if (purchasedAt != null) updateInstalledAt(purchasedAt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportStatsFailure("updateInstalledAt(purchase)", e)
            }
        }
    }

    private fun reportStatsFailure(operation: String, e: Exception) {
        // Best effort: reporting itself must never escalate a stats failure into a crash
        try {
            log(TAG, ERROR) { "$operation failed: ${e.asLog()}" }
            Bugs.report(e)
        } catch (_: Exception) {
            // Nothing else we can do here
        }
    }

    private suspend fun updateInstalledAt(purchasedAt: Instant? = null) {
        val systemInstalledAt = try {
            Instant.fromEpochMilliseconds(usPkgInfo.firstInstallTime)
        } catch (e: Exception) {
            log(TAG, WARN) { "firstInstallTime unavailable: ${e.asLog()}" }
            null
        }
        val (old, new) = _installedFirst.update { saved ->
            resolveInstalledAt(saved, systemInstalledAt, purchasedAt)
        }
        log(TAG) { "Installed at: $new (was $old, system $systemInstalledAt, purchase $purchasedAt)" }
    }

    private suspend fun updateLaunchTime() {
        val oldLaunchTime = _launchedLast.value()
        log(TAG) { "Last launch time was $oldLaunchTime" }
        _launchedLast.value(Clock.System.now())
    }

    private suspend fun updateLaunchCount() {
        val newLaunchCount = _launchedCount.value() + 1
        log(TAG) { "Launch count is $newLaunchCount" }
        _launchedCount.value(newLaunchCount)
    }

    private suspend fun updateLaunchCountBeta() {
        val newLaunchCount = _launchedCountBeta.value() + 1
        log(TAG) { "Launch BETA count is $newLaunchCount" }
        _launchedCountBeta.value(newLaunchCount)
    }

    val history = _updateHistory.flow.map { versions ->
        versions.mapNotNull {
            try {
                Version.parse(it, false)
            } catch (e: VersionFormatException) {
                log(TAG, WARN) { "Invalid version format: $it out of $versions" }
                null
            }
        }
    }

    private suspend fun updateVersionHistory() {
        val history = _updateHistory.value()
        log(TAG) { "Current version history is $history" }

        val lastVersion = history.lastOrNull()
        val current = usPkgInfo.versionName!!
        if (lastVersion != current) {
            val versionHistory = history + current
            log(TAG) { "Update happened, new version history is $versionHistory" }
            _updateHistory.value(versionHistory)
        }
    }

    private val _openedLast = dataStore.createValue<Instant?>("stats.opened.last", null, json)
    private val _openedCount = dataStore.createValue("stats.opened.count", 0)

    fun updateAppOpened() = appScope.launch {
        log(TAG, VERBOSE) { "updateAppOpened()" }
        try {
            updateOpenedTime()
            updateOpenedCount()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportStatsFailure("updateAppOpened()", e)
        }
    }

    private suspend fun updateOpenedTime() {
        val oldOpenedTime = _openedLast.value()
        log(TAG) { "Last open was $oldOpenedTime" }
        _openedLast.value(Clock.System.now())
    }

    private suspend fun updateOpenedCount() {
        val newOpenedcount = _openedCount.value() + 1
        log(TAG) { "Open count is $newOpenedcount" }
        _openedCount.value(newOpenedcount)
    }

    // Lifetime Pro-state history: how often the billing grace period had to save this install, and
    // whether/when Pro was actually lost. Written from the entitlement library's Pro-state hook
    // (gplay); surfaced in every debug log recording so billing complaints arrive with context.
    // Raw preference keys (not DataStoreValues): a transition must update state, counter, and
    // timestamp in ONE transaction.
    private val proStateLastKey = stringPreferencesKey("stats.pro.state.last")
    private val proGraceCountKey = intPreferencesKey("stats.pro.grace.count")
    private val proGraceLastKey = longPreferencesKey("stats.pro.grace.last")
    private val proLostCountKey = intPreferencesKey("stats.pro.lost.count")
    private val proLostLastKey = longPreferencesKey("stats.pro.lost.last")

    enum class ProState { PURCHASED, GRACE, FREE }

    data class ProHistory(
        val lastState: ProState?,
        val graceEngagedCount: Int,
        val graceEngagedLast: Instant?,
        val proLostCount: Int,
        val proLostLast: Instant?,
    )

    // Suspend on purpose: the caller's collector is ordered (billing commit order) and a
    // fire-and-forget launch per update could apply rapid transitions out of order.
    suspend fun updateProState(state: ProState) {
        dataStore.edit { prefs ->
            val previous = parseProState(prefs[proStateLastKey])
            if (previous == state) return@edit
            log(TAG, INFO) { "updateProState(): $previous -> $state" }
            val now = Clock.System.now().toEpochMilliseconds()
            when (proTransitionOf(previous, state)) {
                ProTransition.GRACE_ENGAGED -> {
                    prefs[proGraceCountKey] = (prefs[proGraceCountKey] ?: 0) + 1
                    prefs[proGraceLastKey] = now
                }

                ProTransition.PRO_LOST -> {
                    prefs[proLostCountKey] = (prefs[proLostCountKey] ?: 0) + 1
                    prefs[proLostLastKey] = now
                }

                // First observation (or an unknown/corrupt stored value): baseline only.
                null -> {}
            }
            prefs[proStateLastKey] = state.name
        }
    }

    suspend fun proHistory(): ProHistory {
        val prefs = dataStore.data.first()
        return ProHistory(
            lastState = parseProState(prefs[proStateLastKey]),
            graceEngagedCount = prefs[proGraceCountKey] ?: 0,
            graceEngagedLast = prefs[proGraceLastKey]?.let { Instant.fromEpochMilliseconds(it) },
            proLostCount = prefs[proLostCountKey] ?: 0,
            proLostLast = prefs[proLostLastKey]?.let { Instant.fromEpochMilliseconds(it) },
        )
    }

    internal enum class ProTransition { GRACE_ENGAGED, PRO_LOST }

    companion object {
        internal val TAG = logTag("Debug", "CurriculumVitae")

        private val PURCHASE_LOOKUP_TIMEOUT = 5.seconds
        private val EPOCH = Instant.fromEpochMilliseconds(0)

        // Earliest known date wins: a reinstall resets firstInstallTime, but a restored backup or a
        // Pro purchase proves the user was here before. Epoch 0 counts as unknown.
        internal fun resolveInstalledAt(saved: Instant?, system: Instant?, purchase: Instant?): Instant? =
            listOfNotNull(saved, system, purchase)
                .filter { it > EPOCH }
                .minOrNull()

        // Waits for a settled view: before the store first answers, a paying user can read as free.
        // Null when the store doesn't answer in time; the next launch retries.
        internal suspend fun purchasedAt(views: Flow<EntitlementView>, timeout: Duration): Instant? =
            withTimeoutOrNull(timeout) { views.first { it.settled } }
                ?.upgradedAtMs
                ?.let { Instant.fromEpochMilliseconds(it) }

        // Tolerant of blank/corrupt/future enum names: an unknown stored value must behave like a
        // fresh baseline, not kill the update job or the recorder's history read.
        internal fun parseProState(raw: String?): ProState? =
            raw?.let { r -> ProState.entries.firstOrNull { it.name == r } }

        // Which transitions count: grace only "engages" coming FROM a confirmed purchase, and Pro
        // is only "lost" when a previously Pro-ish state drops to FREE. Everything else (baseline,
        // recovery, unknown previous value) just moves the stored state. Pure and unit-tested.
        internal fun proTransitionOf(previous: ProState?, current: ProState): ProTransition? = when {
            previous == ProState.PURCHASED && current == ProState.GRACE -> ProTransition.GRACE_ENGAGED
            (previous == ProState.PURCHASED || previous == ProState.GRACE) && current == ProState.FREE ->
                ProTransition.PRO_LOST

            else -> null
        }
    }
}
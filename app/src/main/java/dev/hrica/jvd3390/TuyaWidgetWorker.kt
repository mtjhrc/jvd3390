package dev.hrica.jvd3390

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Polls Tuya cloud and pushes a fresh snapshot to every placed widget. */
class TuyaWidgetWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (inputData.getBoolean(KEY_RECONCILE_ONLY, false)) {
            syncPeriodicRefresh(applicationContext)
            return Result.success()
        }

        val config = TuyaSettingsStore.getConfig(applicationContext)
        if (config == null || !hasPlacedWidgets(applicationContext)) {
            // A separate work item cancels idle periodic work, never this worker itself.
            enqueueReconciliation(applicationContext)
            if (config == null) updateAllWeatherWidgets(applicationContext)
            return Result.success()
        }

        return try {
            val json = TuyaClient(applicationContext, config).fetchProperties().getOrThrow()
            val props = json.optJSONObject("result")?.optJSONArray("properties")
            val snapshot = WeatherSnapshot.parse(props).toJson()
            TuyaSettingsStore.saveSnapshot(applicationContext, snapshot)
            // The live flow recomposes active widgets; updateAll wakes inactive ones.
            updateAllWeatherWidgets(applicationContext)
            Result.success()
        } catch (e: Exception) {
            // Network failures and token expiry: let WorkManager back off and retry.
            if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val MAX_RETRIES = 3
        private const val PERIODIC_TAG = "tuya_periodic"
        private const val ONCE_NAME = "tuya_refresh"
        private const val RECONCILE_NAME = "tuya_reconcile"
        private const val KEY_RECONCILE_ONLY = "reconcile_only"
        private val pollingMutex = Mutex()

        fun hasPlacedWidgets(context: Context): Boolean {
            val manager = AppWidgetManager.getInstance(context)
            return listOf(
                ComponentName(context, WeatherWidgetReceiver::class.java),
                ComponentName(context, WeatherWidgetCompactReceiver::class.java),
                ComponentName(context, WeatherWidgetTallReceiver::class.java),
            ).any { component -> manager.getAppWidgetIds(component).isNotEmpty() }
        }

        /** Apply saved settings without creating periodic work when no widgets exist. */
        suspend fun onConfigSaved(context: Context, config: TuyaConfig) {
            pollingMutex.withLock {
                if (hasPlacedWidgets(context)) {
                    schedulePeriodicRefreshLocked(
                        context,
                        config.refreshMinutes,
                        ExistingPeriodicWorkPolicy.UPDATE,
                    )
                } else {
                    cancelPeriodicRefreshLocked(context)
                }
            }
        }

        /** Reconcile polling after a provider is enabled or disabled. */
        suspend fun syncPeriodicRefresh(context: Context) {
            pollingMutex.withLock {
                val config = TuyaSettingsStore.getConfig(context)
                // Check at execution time, not from a stale broadcast hint.
                if (config == null || !hasPlacedWidgets(context)) {
                    cancelPeriodicRefreshLocked(context)
                } else {
                    schedulePeriodicRefreshLocked(
                        context,
                        config.refreshMinutes,
                        ExistingPeriodicWorkPolicy.UPDATE,
                    )
                }
            }
        }

        /** (Re)schedules the periodic poll. Call after saving credentials or a new interval. */
        suspend fun schedulePeriodicRefresh(
            context: Context,
            refreshMinutes: Long = DEFAULT_REFRESH_MINUTES,
            policy: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.UPDATE,
        ) {
            pollingMutex.withLock {
                schedulePeriodicRefreshLocked(context, refreshMinutes, policy)
            }
        }

        suspend fun cancelPeriodicRefresh(context: Context) {
            pollingMutex.withLock {
                cancelPeriodicRefreshLocked(context)
            }
        }

        /** Triggers an immediate one-off refresh (widget tap-to-refresh). */
        suspend fun refreshNow(context: Context) {
            pollingMutex.withLock {
                if (hasPlacedWidgets(context)) {
                    val request = OneTimeWorkRequestBuilder<TuyaWidgetWorker>()
                        .setConstraints(networkConstraints())
                        .build()
                    WorkManager.getInstance(context).enqueueUniqueWork(
                        ONCE_NAME,
                        ExistingWorkPolicy.REPLACE,
                        request,
                    ).await()
                }
            }
        }

        private suspend fun enqueueReconciliation(context: Context) {
            val request = OneTimeWorkRequestBuilder<TuyaWidgetWorker>()
                .setInputData(workDataOf(KEY_RECONCILE_ONLY to true))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                RECONCILE_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            ).await()
        }

        private suspend fun schedulePeriodicRefreshLocked(
            context: Context,
            refreshMinutes: Long,
            policy: ExistingPeriodicWorkPolicy,
        ) {
            val request = PeriodicWorkRequestBuilder<TuyaWidgetWorker>(
                normalizeRefreshMinutes(refreshMinutes),
                TimeUnit.MINUTES,
            )
                .setConstraints(networkConstraints())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_TAG,
                policy,
                request,
            ).await()
        }

        private suspend fun cancelPeriodicRefreshLocked(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_TAG).await()
        }

        private fun networkConstraints(): Constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
    }
}

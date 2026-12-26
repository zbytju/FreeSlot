package com.freeslot.app.sync

import android.content.Context
import android.provider.CalendarContract
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

object SyncWorkScheduler {
    internal const val PERIODIC_WORK_NAME = "freeslot_periodic_sync"
    internal const val CALENDAR_OBSERVER_WORK_NAME = "freeslot_calendar_uri_sync"
    private const val IMMEDIATE_WORK_NAME = "freeslot_immediate_sync"

    fun applySchedule(context: Context, enabled: Boolean, intervalMinutes: Int, isBound: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (!enabled || !isBound) {
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            wm.cancelUniqueWork(CALENDAR_OBSERVER_WORK_NAME)
            return
        }

        val netConstraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val periodic = PeriodicWorkRequestBuilder<ScheduleSyncWorker>(
            intervalMinutes.coerceAtLeast(15).toLong(),
            TimeUnit.MINUTES,
        )
            .setConstraints(netConstraints)
            .setInputData(workDataOf(ScheduleSyncWorker.KEY_TRIGGER to "后台定时"))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .build()

        wm.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            periodic,
        )

        scheduleCalendarObserver(context)
    }

    fun scheduleCalendarObserver(context: Context) {
        val wm = WorkManager.getInstance(context)
        val calConstraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .addContentUriTrigger(CalendarContract.Events.CONTENT_URI, true)
            .addContentUriTrigger(CalendarContract.Instances.CONTENT_URI, true)
            .setTriggerContentUpdateDelay(3, TimeUnit.SECONDS)
            .setTriggerContentMaxDelay(15, TimeUnit.SECONDS)
            .build()

        val observerReq = OneTimeWorkRequestBuilder<ScheduleSyncWorker>()
            .setConstraints(calConstraints)
            .setInputData(
                workDataOf(
                    ScheduleSyncWorker.KEY_TRIGGER to "日历变动自动同步",
                    ScheduleSyncWorker.KEY_REARM_CALENDAR_OBSERVER to true,
                )
            )
            .build()

        wm.enqueueUniqueWork(
            CALENDAR_OBSERVER_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            observerReq,
        )
    }

    fun enqueueImmediateSync(context: Context, trigger: String) {
        val req = OneTimeWorkRequestBuilder<ScheduleSyncWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setInputData(workDataOf(ScheduleSyncWorker.KEY_TRIGGER to trigger))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            IMMEDIATE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            req,
        )
    }
}

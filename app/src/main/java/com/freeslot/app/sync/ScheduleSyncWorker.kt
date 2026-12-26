package com.freeslot.app.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.freeslot.app.FreeSlotApplication

class ScheduleSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? FreeSlotApplication ?: return Result.failure()
        val trigger = inputData.getString(KEY_TRIGGER) ?: "后台定时"
        val res = app.repository.syncNow(trigger)

        // Re-arm the calendar ContentUri observer if this was a calendar-change trigger
        if (inputData.getBoolean(KEY_REARM_CALENDAR_OBSERVER, false)) {
            val settings = app.prefs.current()
            if (settings.autoSyncEnabled && settings.isBound) {
                SyncWorkScheduler.scheduleCalendarObserver(applicationContext)
            }
        }
        return if (res.success) Result.success() else Result.retry()
    }

    companion object {
        const val KEY_TRIGGER = "trigger_source"
        const val KEY_REARM_CALENDAR_OBSERVER = "rearm_calendar_observer"
    }
}

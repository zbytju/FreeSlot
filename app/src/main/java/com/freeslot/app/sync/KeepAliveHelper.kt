package com.freeslot.app.sync

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.work.WorkInfo
import androidx.work.WorkManager

data class KeepAliveStatus(
    val batteryOptimizationIgnored: Boolean = false,
    val backgroundDataAllowed: Boolean = true,
    val periodicWorkActive: Boolean = false,
    val calendarObserverActive: Boolean = false,
    val guardianServiceRunning: Boolean = false,
    val lastHeartbeatMs: Long = 0L,
) {
    val schedulerActive: Boolean
        get() = periodicWorkActive || calendarObserverActive

    val allHealthy: Boolean
        get() = batteryOptimizationIgnored && backgroundDataAllowed && (guardianServiceRunning || schedulerActive)
}

object KeepAliveHelper {

    fun inspect(context: Context): KeepAliveStatus {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryIgnored = runCatching {
            pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        }.getOrDefault(false)

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val bgDataAllowed = runCatching {
            cm?.restrictBackgroundStatus != ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        }.getOrDefault(true)

        val wm = WorkManager.getInstance(context)
        val periodicActive = isUniqueWorkActive(wm, SyncWorkScheduler.PERIODIC_WORK_NAME)
        val observerActive = isUniqueWorkActive(wm, SyncWorkScheduler.CALENDAR_OBSERVER_WORK_NAME)

        return KeepAliveStatus(
            batteryOptimizationIgnored = batteryIgnored,
            backgroundDataAllowed = bgDataAllowed,
            periodicWorkActive = periodicActive,
            calendarObserverActive = observerActive,
            guardianServiceRunning = FreeSlotGuardService.isRunning,
            lastHeartbeatMs = FreeSlotGuardService.lastHeartbeatMs.value,
        )
    }

    fun applyExcludeFromRecents(activity: Activity, exclude: Boolean) {
        val am = activity.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        runCatching {
            am.appTasks.forEach { task ->
                task.setExcludeFromRecents(exclude)
            }
        }
    }

    private fun isUniqueWorkActive(wm: WorkManager, name: String): Boolean {
        return runCatching {
            val infos = wm.getWorkInfosForUniqueWork(name).get()
            infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
        }.getOrDefault(false)
    }

    /**
     * Request direct battery optimization exemption dialog; fall back to battery settings or app details.
     */
    @SuppressLint("BatteryLife")
    fun openBatteryOptimizationSettings(context: Context): Boolean {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val intents = listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
        )
        return launchFirstAvailable(context, intents)
    }

    /**
     * Open system app details page so the user can allow auto-start / background launch.
     */
    fun openAppDetailsSettings(context: Context): Boolean {
        val pkgUri = Uri.parse("package:${context.packageName}")
        return launchFirstAvailable(
            context,
            listOf(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)),
        )
    }

    /**
     * Open background data exemption screen when Data Saver restricts this app.
     */
    fun openBackgroundDataSettings(context: Context): Boolean {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val intents = listOf(
            Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS, pkgUri),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
        )
        return launchFirstAvailable(context, intents)
    }

    private fun launchFirstAvailable(context: Context, intents: List<Intent>): Boolean {
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val ok = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }
}

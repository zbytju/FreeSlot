package com.freeslot.app.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.freeslot.app.FreeSlotApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (
            action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != "android.intent.action.QUICKBOOT_POWERON"
        ) return
        val app = context.applicationContext as? FreeSlotApplication ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val s = app.prefs.current()
                SyncWorkScheduler.applySchedule(context, s.autoSyncEnabled, s.syncIntervalMinutes, s.isBound)
                FreeSlotGuardService.syncState(context, s)
            } finally {
                pending.finish()
            }
        }
    }
}

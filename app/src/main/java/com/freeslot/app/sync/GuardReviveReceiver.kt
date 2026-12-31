package com.freeslot.app.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.freeslot.app.FreeSlotApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class GuardReviveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_REVIVE) return
        val app = context.applicationContext as? FreeSlotApplication ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val s = app.prefs.current()
                if (FreeSlotGuardService.shouldRun(s)) {
                    FreeSlotGuardService.syncState(context, s)
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_REVIVE = "com.freeslot.app.ACTION_GUARD_REVIVE"
    }
}

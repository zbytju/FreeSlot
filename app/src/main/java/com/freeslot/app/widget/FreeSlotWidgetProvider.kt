package com.freeslot.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import com.freeslot.app.FreeSlotApplication
import com.freeslot.app.MainActivity
import com.freeslot.app.R
import com.freeslot.app.engine.LiveState
import com.freeslot.app.engine.OverrideEffect
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class FreeSlotWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                updateWidgets(context, appWidgetManager, appWidgetIds)
            } finally {
                pending.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        if (action !in setOf(ACTION_BUSY_1H, ACTION_FREE_1H, ACTION_SYNC_NOW)) return
        val app = context.applicationContext as? FreeSlotApplication ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (action) {
                    ACTION_BUSY_1H -> {
                        app.repository.createQuickOverrideNow(60, OverrideEffect.FORCE_BUSY, "小组件快捷忙碌 1h")
                        app.repository.syncNow("桌面小组件")
                    }
                    ACTION_FREE_1H -> {
                        app.repository.createQuickOverrideNow(60, OverrideEffect.FORCE_FREE, "小组件快捷空闲 1h")
                        app.repository.syncNow("桌面小组件")
                    }
                    ACTION_SYNC_NOW -> {
                        app.repository.syncNow("桌面小组件")
                    }
                }
                refreshAll(context)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_BUSY_1H = "com.freeslot.app.ACTION_WIDGET_BUSY_1H"
        const val ACTION_FREE_1H = "com.freeslot.app.ACTION_WIDGET_FREE_1H"
        const val ACTION_SYNC_NOW = "com.freeslot.app.ACTION_WIDGET_SYNC_NOW"

        suspend fun refreshAll(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, FreeSlotWidgetProvider::class.java))
            if (ids.isNotEmpty()) {
                updateWidgets(context, mgr, ids)
            }
        }

        private suspend fun updateWidgets(
            context: Context,
            manager: AppWidgetManager,
            widgetIds: IntArray,
        ) {
            val app = context.applicationContext as? FreeSlotApplication ?: return
            val settings = app.prefs.current()
            val snapshot = app.repository.computeLocalSnapshot(settings)
            val live = snapshot.liveStatus

            val statusColor = when (live.state) {
                LiveState.FREE -> Color.parseColor("#059669")
                LiveState.BUSY -> Color.parseColor("#DC2626")
                LiveState.TENTATIVE -> Color.parseColor("#D97706")
                LiveState.REST -> Color.parseColor("#64748B")
            }

            val syncMeta = if (settings.lastSyncedAtMs > 0L) {
                "同步 " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(settings.lastSyncedAtMs))
            } else {
                "未同步"
            }

            val openIntent = Intent(context, MainActivity::class.java)
            val openPi = PendingIntent.getActivity(
                context,
                100,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            fun actionPi(action: String, reqCode: Int): PendingIntent {
                val i = Intent(context, FreeSlotWidgetProvider::class.java).apply { this.action = action }
                return PendingIntent.getBroadcast(
                    context,
                    reqCode,
                    i,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            }

            for (id in widgetIds) {
                val views = RemoteViews(context.packageName, R.layout.widget_freeslot).apply {
                    setTextViewText(R.id.widgetStatus, live.headline)
                    setTextColor(R.id.widgetStatus, statusColor)
                    setTextViewText(R.id.widgetSubtitle, live.subtitle)
                    setTextViewText(R.id.widgetSyncMeta, syncMeta)
                    setOnClickPendingIntent(R.id.widgetRoot, openPi)
                    setOnClickPendingIntent(R.id.widgetBtnBusy, actionPi(ACTION_BUSY_1H, 101))
                    setOnClickPendingIntent(R.id.widgetBtnFree, actionPi(ACTION_FREE_1H, 102))
                    setOnClickPendingIntent(R.id.widgetBtnSync, actionPi(ACTION_SYNC_NOW, 103))
                }
                manager.updateAppWidget(id, views)
            }
        }
    }
}

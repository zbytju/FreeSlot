package com.freeslot.app.sync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.freeslot.app.MainActivity
import com.freeslot.app.R

object InboxNotifier {
    private const val CHANNEL_ID = "freeslot_ai_inbox"

    private fun ensureChannel(context: Context): NotificationManager? {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return null
        val ch = NotificationChannel(
            CHANNEL_ID,
            "AI 日程提炼与待确认提醒",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "收到待确认活动或已自动写入手机日历时发送温和提醒"
        }
        nm.createNotificationChannel(ch)
        return nm
    }

    private fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33) {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    fun notifyInboxUpdate(context: Context, idSeed: String, title: String, body: String) {
        if (!canPost(context)) return
        val nm = ensureChannel(context) ?: return
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_tab", "inbox")
        }
        val pi = PendingIntent.getActivity(
            context,
            idSeed.hashCode(),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(idSeed.hashCode(), notif)
    }
}

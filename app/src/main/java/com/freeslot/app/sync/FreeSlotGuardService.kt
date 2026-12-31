package com.freeslot.app.sync

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.CalendarContract
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.freeslot.app.FreeSlotApplication
import com.freeslot.app.MainActivity
import com.freeslot.app.R
import com.freeslot.app.data.FreeSlotSettings
import com.freeslot.app.engine.GuardHeartbeatAction
import com.freeslot.app.engine.GuardSyncPolicy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Low-power silent foreground guardian service.
 *
 * Elevates process priority above cached-process reclamation and runs a tiny ~150B cloud ping
 * heartbeat so incoming AI schedule items and local calendar edits sync reliably even when
 * vendor background job throttling delays WorkManager.
 */
class FreeSlotGuardService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var heartbeatJob: Job? = null
    private var calendarDebounceJob: Job? = null
    private var calendarObserver: ContentObserver? = null
    private val calendarDirty = AtomicBoolean(false)
    @Volatile
    private var lastNotificationText: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        _isRunning.value = true
        promoteToForeground("后台守护运行中 · 正在检查云端收件箱")
        registerCalendarObserver()
        startHeartbeatLoop(initialDelayMs = 1_500L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_CONFIG -> {
                // Re-read settings and kick a fresh cycle without tearing down the service
                startHeartbeatLoop(initialDelayMs = 1_000L)
            }
            else -> {
                if (heartbeatJob?.isActive != true) {
                    startHeartbeatLoop(initialDelayMs = 1_500L)
                }
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val app = applicationContext as? FreeSlotApplication ?: return
        scope.launch {
            val s = runCatching { app.prefs.current() }.getOrNull() ?: return@launch
            if (shouldRun(s)) {
                scheduleReviveAlarm(applicationContext, delayMs = 1_500L)
            }
        }
    }

    override fun onDestroy() {
        unregisterCalendarObserver()
        heartbeatJob?.cancel()
        calendarDebounceJob?.cancel()
        scope.cancel()
        _isRunning.value = false
        super.onDestroy()
    }

    private fun registerCalendarObserver() {
        val app = applicationContext as? FreeSlotApplication ?: return
        if (!app.calendarReader.hasCalendarPermission()) return
        if (calendarObserver != null) return

        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                calendarDirty.set(true)
                calendarDebounceJob?.cancel()
                calendarDebounceJob = scope.launch {
                    delay(4_000L)
                    runHeartbeatTick(forceFullIfCalendarDirty = true)
                }
            }
        }
        val registered = runCatching {
            contentResolver.registerContentObserver(CalendarContract.Events.CONTENT_URI, true, observer)
            true
        }.getOrDefault(false)
        if (registered) {
            calendarObserver = observer
        }
    }

    private fun unregisterCalendarObserver() {
        val obs = calendarObserver ?: return
        runCatching { contentResolver.unregisterContentObserver(obs) }
        calendarObserver = null
    }

    private fun startHeartbeatLoop(initialDelayMs: Long) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            delay(initialDelayMs)
            while (isActive) {
                val app = applicationContext as? FreeSlotApplication ?: break
                val settings = runCatching { app.prefs.current() }.getOrNull()
                if (settings == null || !shouldRun(settings)) {
                    stopSelf()
                    break
                }
                if (calendarObserver == null && app.calendarReader.hasCalendarPermission()) {
                    registerCalendarObserver()
                }
                runHeartbeatTick(forceFullIfCalendarDirty = false)
                val pollMs = settings.inboxPollMinutes.coerceIn(2, 15) * 60_000L
                delay(pollMs)
            }
        }
    }

    private suspend fun runHeartbeatTick(forceFullIfCalendarDirty: Boolean) {
        val app = applicationContext as? FreeSlotApplication ?: return
        val settings = runCatching { app.prefs.current() }.getOrNull() ?: return
        if (!shouldRun(settings)) {
            stopSelf()
            return
        }
        if (!isNetworkConnected()) {
            updateNotificationIfChanged("等待网络恢复 · 每 ${settings.inboxPollMinutes} 分钟快检收件箱")
            return
        }

        val nowMs = System.currentTimeMillis()
        val dirty = calendarDirty.getAndSet(false)
        val ping = app.repository.pingCloudStatus().getOrNull()
        val action = GuardSyncPolicy.decideAction(
            ping = ping,
            nowMs = nowMs,
            lastSyncedAtMs = settings.lastSyncedAtMs,
            syncIntervalMinutes = settings.syncIntervalMinutes,
            calendarDirty = dirty || (forceFullIfCalendarDirty && dirty),
        )

        var statusNote = "每 ${settings.inboxPollMinutes} 分钟快检"
        when (action) {
            GuardHeartbeatAction.FULL_SYNC -> {
                val trigger = if (dirty) "守护监听日历变动" else "后台守护定时"
                val res = app.repository.syncNow(trigger)
                statusNote = if (res.success) "已同步 ${res.blockCount} 段日程" else "网络波动，稍后重试"
            }
            GuardHeartbeatAction.PULL_INBOX_ONLY -> {
                val inboxRes = app.repository.fetchAndProcessCloudInbox()
                statusNote = if (inboxRes.isSuccess) {
                    val pending = inboxRes.getOrNull()?.count { it.state == "pending" } ?: 0
                    if (pending > 0) "收到 $pending 条待确认日程" else "已自动同步云端重要日程"
                } else {
                    "收件箱拉取重试中"
                }
            }
            GuardHeartbeatAction.NONE -> {
                val pending = ping?.pendingInboxCount ?: 0
                statusNote = if (pending > 0) {
                    "$pending 条待确认 · 每 ${settings.inboxPollMinutes} 分钟快检"
                } else {
                    "运行正常 · 每 ${settings.inboxPollMinutes} 分钟快检"
                }
            }
        }

        val checkedAt = System.currentTimeMillis()
        _lastHeartbeatMs.value = checkedAt
        val hhmm = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(checkedAt))
        updateNotificationIfChanged("$statusNote（上次检查 $hhmm）")
    }

    private fun isNetworkConnected(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        return runCatching {
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
    }

    private fun promoteToForeground(contentText: String) {
        ensureChannel(this)
        lastNotificationText = contentText
        val notif = buildNotification(contentText)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }
    }

    private fun updateNotificationIfChanged(contentText: String) {
        if (contentText == lastNotificationText) return
        lastNotificationText = contentText
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.notify(NOTIFICATION_ID, buildNotification(contentText)) }
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("空隙 · 后台日程守护中")
            .setContentText(contentText)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "freeslot_bg_guard"
        const val NOTIFICATION_ID = 4102
        const val ACTION_START = "com.freeslot.app.ACTION_GUARD_START"
        const val ACTION_REFRESH_CONFIG = "com.freeslot.app.ACTION_GUARD_REFRESH"
        const val ACTION_STOP = "com.freeslot.app.ACTION_GUARD_STOP"

        private val _isRunning = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunning.asStateFlow()
        val isRunning: Boolean
            get() = _isRunning.value

        private val _lastHeartbeatMs = MutableStateFlow(0L)
        val lastHeartbeatMs: StateFlow<Long> = _lastHeartbeatMs.asStateFlow()

        fun shouldRun(settings: FreeSlotSettings): Boolean =
            settings.isBound && settings.autoSyncEnabled && settings.foregroundGuardianEnabled

        fun syncState(context: Context, settings: FreeSlotSettings) {
            val appCtx = context.applicationContext
            if (shouldRun(settings)) {
                val intent = Intent(appCtx, FreeSlotGuardService::class.java).apply {
                    action = if (isRunning) ACTION_REFRESH_CONFIG else ACTION_START
                }
                runCatching {
                    ContextCompat.startForegroundService(appCtx, intent)
                }
            } else if (isRunning) {
                val intent = Intent(appCtx, FreeSlotGuardService::class.java).apply {
                    action = ACTION_STOP
                }
                runCatching { appCtx.stopService(intent) }
            }
        }

        fun scheduleReviveAlarm(context: Context, delayMs: Long = 1_500L) {
            val appCtx = context.applicationContext
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(appCtx, GuardReviveReceiver::class.java).apply {
                action = GuardReviveReceiver.ACTION_REVIVE
            }
            val pi = PendingIntent.getBroadcast(
                appCtx,
                NOTIFICATION_ID + 1,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val triggerAt = SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(1_000L)
            runCatching {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        }

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val ch = NotificationChannel(
                CHANNEL_ID,
                "后台防杀守护与收件箱监听",
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = "保持轻量静默前台守护，防止系统回收后台并及时同步云端日程；可直接在系统通知设置中折叠隐藏"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
            }
            nm.createNotificationChannel(ch)
        }
    }
}

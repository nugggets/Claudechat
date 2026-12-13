package com.nugggets.claudechat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Фоновый Foreground Service: не даёт Android оборвать сетевой поток генерации,
 * когда пользователь переключается на другой чат, сворачивает приложение или гасит экран.
 */
class GenService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var inForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel(this)
        val action = intent?.action ?: ACTION_SYNC

        if (action == ACTION_STOP_CHAT) {
            val cid = intent?.getStringExtra(EXTRA_CHAT_ID) ?: ""
            if (cid.isNotEmpty()) ChatEngine.stop(applicationContext, cid)
        } else if (action == ACTION_STOP_ALL) {
            ChatEngine.stopAll(applicationContext)
        }

        val count = ChatEngine.activeCount()
        val notif = buildNotification()

        // Android требует вызвать startForeground() до stopSelf(), если сервис запущен через startForegroundService()
        if (!inForeground) {
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(NOTIF_ID, notif)
                }
                inForeground = true
                Diag.bg("GenService переведён в Foreground (active=$count)")
            } catch (e: Exception) {
                Diag.logErr("GenService.startForeground", e)
            }
        } else if (count > 0) {
            try {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID, notif)
            } catch (_: Exception) {
            }
        }

        if (count <= 0) {
            Diag.bg("GenService остановлен (активных задач нет)")
            releaseWakeLock()
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        acquireWakeLock()
        return START_NOT_STICKY
    }

    private fun buildNotification(): Notification {
        val summary = ChatEngine.activeSummary()
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (summary.firstChatId.isNotEmpty()) putExtra(EXTRA_CHAT_ID, summary.firstChatId)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPi = PendingIntent.getActivity(this, 1, openIntent, piFlags)

        val stopIntent = Intent(this, GenService::class.java).apply {
            if (summary.count == 1 && summary.firstChatId.isNotEmpty()) {
                action = ACTION_STOP_CHAT
                putExtra(EXTRA_CHAT_ID, summary.firstChatId)
            } else {
                action = ACTION_STOP_ALL
            }
        }
        val stopPi = PendingIntent.getForegroundService(this, 2, stopIntent, piFlags)

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_fg)
            .setContentTitle(summary.title)
            .setContentText(summary.subtitle)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .addAction(
                Notification.Action.Builder(
                    null as android.graphics.drawable.Icon?,
                    if (summary.count > 1) "Остановить все" else "Остановить",
                    stopPi
                ).build()
            )
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    private fun acquireWakeLock() {
        try {
            val wl = wakeLock ?: run {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ClaudeChat:GenWakeLock").apply {
                    setReferenceCounted(false)
                }.also { wakeLock = it }
            }
            if (!wl.isHeld) {
                wl.acquire(15 * 60 * 1000L)
            }
        } catch (e: Exception) {
            Diag.logErr("GenService.acquireWakeLock", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() {
        if (!inForeground) return
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                stopForeground(true)
            }
        } catch (_: Exception) {
        }
        inForeground = false
    }

    override fun onDestroy() {
        releaseWakeLock()
        stopForegroundCompat()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "claudechat_gen"
        const val NOTIF_ID = 401
        const val ACTION_SYNC = "com.nugggets.claudechat.GEN_SYNC"
        const val ACTION_STOP_CHAT = "com.nugggets.claudechat.GEN_STOP_CHAT"
        const val ACTION_STOP_ALL = "com.nugggets.claudechat.GEN_STOP_ALL"
        const val EXTRA_CHAT_ID = "chat_id"

        @Volatile
        private var lastNotifyMs = 0L

        private fun ensureChannel(c: Context) {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Фоновая генерация ответов",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Показывает прогресс ответа ИИ, пока вы в другом чате или приложении"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }

        /** Запускает или останавливает Foreground Service в зависимости от активных задач ChatEngine. */
        fun sync(context: Context, force: Boolean = true) {
            val app = context.applicationContext
            val now = System.currentTimeMillis()
            if (!force && now - lastNotifyMs < 1400L) return
            lastNotifyMs = now
            val active = ChatEngine.activeCount()
            val intent = Intent(app, GenService::class.java).setAction(ACTION_SYNC)
            try {
                if (active > 0) {
                    app.startForegroundService(intent)
                } else {
                    app.stopService(intent)
                }
            } catch (e: Exception) {
                Diag.log("GenService.sync: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }
}

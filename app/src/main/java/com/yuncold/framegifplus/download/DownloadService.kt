// SPDX-License-Identifier: GPL-3.0-only
package com.yuncold.framegifplus.download

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import com.yuncold.framegifplus.MainActivity
import com.yuncold.framegifplus.R
import kotlinx.coroutines.*

class DownloadService : Service() {
    private companion object {
        const val CHANNEL = "media-downloads"
        const val ACTIVE = 281
        const val FINISHED = 282
        const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    }
    private val manager by lazy { getSystemService(NotificationManager::class.java)!! }
    private val queue by lazy { Downloads.get(this) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var lock: PowerManager.WakeLock? = null
    private var active = false

    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "素材下载", NotificationManager.IMPORTANCE_LOW))
        scope.launch {
            var last = 0L
            var id = ""
            queue.state.collect { rows ->
                val row = rows.firstOrNull { it.phase == Phase.RUNNING } ?: return@collect
                val now = SystemClock.elapsedRealtime()
                if (active && (id != row.id || now - last > 600)) {
                    id = row.id
                    last = now
                    notifyUser(ACTIVE, progress(row))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!active) {
            try {
                startForeground(ACTIVE, progress(null), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                active = true
            } catch (_: RuntimeException) {
                queue.detached(this)
                stopSelf(startId)
                return START_NOT_STICKY
            }
            runCatching {
                lock = getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                    "FrameGIFPlus:Download")?.apply { acquire(6 * 3600000L) }
            }
        }
        intent?.getStringExtra("cancel")?.let(queue::cancel)
        queue.attach(this, startId)
        return START_NOT_STICKY
    }

    private fun notification() = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification)
        .setContentIntent(PendingIntent.getActivity(this, ACTIVE, Intent(this, MainActivity::class.java)
            .putExtra("com.yuncold.framegifplus.OPEN_TAB", "downloads"), FLAGS))
        .setContentTitle("FrameGIF Plus · 素材下载")

    private fun progress(row: Download?): Notification {
        val value = row?.progress?.let { (it * 100).toInt() }
        val builder = notification().setOnlyAlertOnce(true).setOngoing(true)
            .setContentText((row?.note ?: "准备下载") + (value?.let { " · $it%" } ?: ""))
            .setProgress(100, value ?: 0, value == null)
        if (row != null) {
            val intent = Intent(this, DownloadService::class.java).setIdentifier(row.id).putExtra("cancel", row.id)
            builder.addAction(Notification.Action.Builder(null, "取消下载", PendingIntent.getService(this, ACTIVE, intent, FLAGS)).build())
        }
        return builder.build()
    }

    private fun notifyUser(id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        runCatching { manager.notify(id, notification) }
    }

    internal fun finishBatch(id: Int, done: Int, failed: Int, paused: Int) {
        if (!stopSelfResult(id)) return
        leave()
        val summary = if (paused > 0) "已暂停 $paused 个，点按返回应用继续下载" else "完成 $done 个，失败 $failed 个。点按查看下载"
        if (done + failed + paused > 0) notifyUser(FINISHED, notification().setAutoCancel(true)
            .setContentText(summary).build())
    }

    private fun leave() {
        active = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        runCatching { lock?.takeIf { it.isHeld }?.release() }
        lock = null
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        try {
            queue.detached(this, timeout = true)
            leave()
        } finally {
            stopSelf()
        }
        notifyUser(FINISHED, notification().setAutoCancel(true)
            .setContentText("后台下载时长已用完，点按返回应用继续下载").build())
    }

    override fun onDestroy() {
        scope.cancel()
        if (active) {
            queue.detached(this)
            leave()
        }
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}

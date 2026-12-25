package io.github.hogu59.hwik

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** 다른 앱으로 넘어가거나 화면을 꺼도 전송이 끝날 때까지 앱을 살려 둔다. */
class TransferService : Service() {
    private val scope = MainScope()
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Hwik:transfer")
    }
    private var watching: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.transfer_channel), NotificationManager.IMPORTANCE_LOW)
        notifications.createNotificationChannel(channel)
        wakeLock.acquire(TimeUnit.HOURS.toMillis(6))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        watching?.cancel()
        watching = scope.launch {
            (application as HwikApplication).engine.state
                .map { state -> state.transfers.filter { it.isActive } }
                .takeWhile { it.isNotEmpty() }
                .map { active -> percent(active.sumOf { it.doneBytes }, active.sumOf { it.totalBytes }) }
                .distinctUntilChanged()
                .collect { notifications.notify(NOTIFICATION_ID, notification(it)) }
            stopSelf(startId)
        }
        // 이 값이어야 인텐트로 받은 읽기 권한이 서비스가 끝날 때까지 유지된다.
        return START_REDELIVER_INTENT
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock.release()
        super.onDestroy()
    }

    private fun notification(percent: Int): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.transferring))
            .setProgress(100, percent, percent == 0)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun percent(done: Long, total: Long): Int = if (total == 0L) 0 else (done * 100 / total).toInt().coerceIn(0, 100)

    private companion object {
        const val CHANNEL_ID = "transfer"
        const val NOTIFICATION_ID = 1
    }
}

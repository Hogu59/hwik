package io.github.hogu59.hwik

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * 화면이 없어도 앱을 살려 둔다.
 *
 * 전송이 끝날 때까지, `앱을 닫아도 받기`를 켰으면 끌 때까지 떠 있는다.
 */
class HwikService : Service() {
    private val scope = MainScope()
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Hwik:transfer")
            .apply { setReferenceCounted(false) }
    }
    private var watching: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val engine = (application as HwikApplication).engine
        val now = engine.state.value
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(now.percent),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        watching?.cancel()
        watching = scope.launch {
            engine.state
                .takeWhile { it.hasActiveTransfer || it.alwaysReceive }
                .map { it.percent }
                .distinctUntilChanged()
                .collect(::show)
            stopSelf(startId)
        }
        // 전송 중에는 이 값이어야 인텐트로 받은 읽기 권한이 유지된다. 평소에는 시스템이 몇 번을 죽여도 다시 뜨게 한다.
        return if (now.hasActiveTransfer) START_REDELIVER_INTENT else START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock.release()
        super.onDestroy()
    }

    /** 전송하는 동안에만 CPU를 깨워 둔다. */
    private fun show(percent: Int?) {
        if (percent == null) wakeLock.release() else wakeLock.acquire(TimeUnit.HOURS.toMillis(6))
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(percent))
    }

    private fun notification(percent: Int?): Notification {
        val builder = if (percent == null) {
            notification(Channel.Waiting, getString(R.string.waiting))
                .setContentText(getString(R.string.waiting_detail))
                .setShowWhen(false)
                .addAction(0, getString(R.string.turn_off), HwikReceiver.intentFor(this, HwikReceiver.TURN_OFF))
        } else {
            notification(Channel.Transfer, getString(R.string.transferring)).setProgress(100, percent, percent == 0)
        }
        return builder.setOngoing(true).setOnlyAlertOnce(true).build()
    }

    /** 진행 중인 전송 전체의 진행률. 전송이 없으면 null. */
    private val HwikState.percent: Int?
        get() {
            val active = transfers.filter { it.isActive }.ifEmpty { return null }
            val total = active.sumOf { it.totalBytes }
            return if (total == 0L) 0 else (active.sumOf { it.doneBytes } * 100 / total).toInt().coerceIn(0, 100)
        }

    companion object {
        private const val NOTIFICATION_ID = 1

        /** 서비스를 띄운다. [granted]는 서비스가 떠 있는 동안에도 읽어야 하는 항목이다. */
        fun start(context: Context, granted: ClipData? = null) {
            val intent = Intent(context, HwikService::class.java)
            if (granted != null) {
                intent.clipData = granted
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: IllegalStateException) {
                // 앱을 벗어난 사이에 시작된 일이라 시스템이 막았다. 다음에 화면이 보일 때 다시 띄운다.
            }
        }
    }
}

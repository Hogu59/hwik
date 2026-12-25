package io.github.hogu59.hwik

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import io.github.hogu59.hwik.engine.HwikEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.minutes

class HwikApplication : Application() {
    val engine: HwikEngine by lazy {
        HwikEngine(
            dataDir = noBackupFilesDir,
            store = MediaStoreFileStore(contentResolver),
            deviceName = Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL,
            deviceModel = Build.MODEL,
            deviceType = DeviceType.Mobile,
        )
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        val scope = MainScope()
        val isVisible = ProcessLifecycleOwner.get().lifecycle.currentStateFlow
            .map { it.isAtLeast(Lifecycle.State.STARTED) }
            .stateIn(scope, SharingStarted.Eagerly, false)
        // 전송 중이거나 `앱을 닫아도 받기`를 켜서, 화면이 없어도 살아 있어야 하는지.
        val isNeeded = engine.state
            .map { it.hasActiveTransfer || it.alwaysReceive }
            .stateIn(scope, SharingStarted.Eagerly, false)
        val isOnline = combine(isInUse(isVisible), isNeeded) { inUse, needed -> inUse || needed }
            .stateIn(scope, SharingStarted.Eagerly, false)

        scope.launch { isVisible.collect(engine::setVisible) }
        scope.launch { isOnline.collect { if (it) engine.start() else engine.stop() } }
        scope.launch { hearWhileScreenOn(isOnline) }
        scope.launch {
            // 시스템이 서비스를 죽였더라도 앱을 열면 다시 띄우도록 화면이 바뀔 때마다 확인한다.
            combine(isNeeded, isVisible) { needed, _ -> needed }.collect { if (it) HwikService.start(this@HwikApplication) }
        }
        scope.launch { Notifier(this@HwikApplication, engine).run(isVisible) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun isInUse(isVisible: Flow<Boolean>): Flow<Boolean> = isVisible.transformLatest { visible ->
        if (!visible) delay(1.minutes) // 파일 선택 화면처럼 잠깐 벗어났을 때는 연결을 유지한다.
        emit(visible)
    }.onStart { emit(false) }

    /**
     * 화면이 켜져 있을 때만 다른 기기의 알림을 듣는다.
     *
     * 꺼져 있을 때도 들으면 네트워크에 오가는 온갖 알림에 폰이 깨어나 배터리를 쓴다. 그동안에는 상대가 기억해 둔 주소로 찾아온다.
     */
    private suspend fun hearWhileScreenOn(isOnline: Flow<Boolean>) {
        val lock = getSystemService(WifiManager::class.java).createMulticastLock("Hwik").apply { setReferenceCounted(false) }
        combine(isOnline, isScreenOn()) { online, screenOn -> online && screenOn }
            .distinctUntilChanged()
            .collect { if (it) lock.acquire() else lock.release() }
    }

    private fun isScreenOn(): Flow<Boolean> = callbackFlow {
        val power = getSystemService(PowerManager::class.java)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(power.isInteractive)
            }
        }
        registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) })
        send(power.isInteractive)
        awaitClose { unregisterReceiver(receiver) }
    }
}

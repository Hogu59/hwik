package io.github.hogu59.hwik

import android.app.Application
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import io.github.hogu59.hwik.engine.HwikEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
        ProcessLifecycleOwner.get().lifecycle.addObserver(EngineSwitch())
    }

    /** 앱을 쓰는 동안에만 다른 기기에 보이게 한다. */
    private inner class EngineSwitch : DefaultLifecycleObserver {
        private val scope = MainScope()
        private val multicastLock = getSystemService(WifiManager::class.java)
            .createMulticastLock("Hwik")
            .apply { setReferenceCounted(false) }
        private var stopping: Job? = null

        override fun onStart(owner: LifecycleOwner) {
            stopping?.cancel()
            multicastLock.acquire()
            engine.start()
        }

        override fun onStop(owner: LifecycleOwner) {
            stopping = scope.launch {
                delay(1.minutes) // 파일 선택 화면처럼 잠깐 벗어났을 때는 연결을 유지한다.
                engine.state.first { !it.hasActiveTransfer }
                engine.stop()
                multicastLock.release()
            }
        }
    }
}

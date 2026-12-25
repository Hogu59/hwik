package io.github.hogu59.hwik

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.hogu59.hwik.ui.App
import io.github.hogu59.hwik.ui.PlatformUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val engine get() = (application as HwikApplication).engine

    /** 이 화면이 읽기 권한을 받은 항목. */
    private var grantedUris: List<Uri> = emptyList()
    private var sendAfterPick: Device? = null

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val device = sendAfterPick
        sendAfterPick = null
        if (uris.isNotEmpty()) select(uris, device)
    }

    // 거절해도 전송은 된다. 진행 상황 알림만 보이지 않는다.
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val alwaysReceivePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { askToStayAwake() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) selectShared(intent)

        val platform = PlatformUi(
            pickFiles = { device ->
                sendAfterPick = device
                picker.launch(arrayOf("*/*"))
            },
            copyText = { text ->
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text))
            },
            showReceived = { startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) },
            setAlwaysReceive = ::setAlwaysReceive,
        )
        setContent {
            val state by engine.state.collectAsState()
            App(state, engine, platform)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                engine.state
                    .map { state -> state.transfers.firstOrNull { it.isActive }?.id }
                    .distinctUntilChanged()
                    .filterNotNull()
                    .collect {
                        if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        keepTransferring()
                    }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        selectShared(intent)
    }

    private fun setAlwaysReceive(enabled: Boolean) {
        engine.setAlwaysReceive(enabled)
        if (!enabled) return
        if (Build.VERSION.SDK_INT >= 33) {
            alwaysReceivePermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            askToStayAwake()
        }
    }

    /** 절전 예외가 아니면, 특히 삼성 폰에서는 화면이 꺼진 뒤 서비스가 멈춘다. */
    @SuppressLint("BatteryLife") // 스토어에 올리지 않는 앱이라 정책 제한을 받지 않는다.
    private fun askToStayAwake() {
        if (getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) return
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:$packageName".toUri()))
    }

    private fun selectShared(intent: Intent) {
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()

            else -> return
        }
        // file:// 주소를 받으면 다른 앱이 이 앱의 비공개 파일을 보내게 할 수 있다.
        val shared = uris.filter { it.scheme == ContentResolver.SCHEME_CONTENT }
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        if (shared.isNotEmpty()) select(shared, device = null) else if (!text.isNullOrBlank()) engine.selectText(text)
    }

    private fun select(uris: List<Uri>, device: Device?) {
        grantedUris = uris
        lifecycleScope.launch {
            engine.select(withContext(Dispatchers.IO) { uris.map { UriSource(contentResolver, it) } })
            if (device != null) engine.send(device)
        }
    }

    /** 공유받은 항목의 읽기 권한은 이 화면이 닫히면 사라지므로 서비스에도 넘긴다. */
    private fun keepTransferring() {
        val first = grantedUris.firstOrNull() ?: return
        val clip = ClipData.newRawUri(null, first)
        grantedUris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        try {
            HwikService.start(this, clip)
        } catch (e: SecurityException) {
            // 공유한 앱이 권한을 주지 않은 항목이 섞여 있다. 읽을 수 있는 것만이라도 보낸다.
        }
    }
}

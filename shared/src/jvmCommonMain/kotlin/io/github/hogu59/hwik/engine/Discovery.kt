package io.github.hogu59.hwik.engine

import io.github.hogu59.hwik.Device
import io.github.hogu59.hwik.HwikState
import io.github.hogu59.hwik.NetworkStatus
import io.github.hogu59.hwik.net.LocalInterface
import io.github.hogu59.hwik.net.Multicast
import io.github.hogu59.hwik.net.PeerClient
import io.github.hogu59.hwik.net.localInterfaces
import io.github.hogu59.hwik.protocol.DEFAULT_PORT
import io.github.hogu59.hwik.protocol.DeviceInfo
import io.github.hogu59.hwik.protocol.ProtocolJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// UDP는 쉽게 유실되고 막 연결된 기기는 응답이 늦어서 여러 번 알린다.
private val ANNOUNCE_DELAYS = listOf(100.milliseconds, 500.milliseconds, 2.seconds)
private val ANSWER_GRACE = 1.seconds
private val INTERFACE_CHECK_INTERVAL = 5.seconds
private const val MAX_PARALLEL_PROBES = 50

internal val deviceOrder: Comparator<Device> = compareByDescending<Device> { it.isFavorite }.thenBy { it.alias }

/** 같은 네트워크의 기기를 찾아 [HwikState.devices]에 반영한다. */
internal class Discovery(
    private val scope: CoroutineScope,
    private val client: PeerClient,
    private val multicast: Multicast?,
    private val self: () -> DeviceInfo,
    private val state: MutableStateFlow<HwikState>,
    private val settings: SettingsFile,
    /** 주소를 하나씩 확인해도 되는지. 화면이 없을 때 낯선 네트워크를 훑지 않게 한다. */
    private val mayScan: () -> Boolean,
) {
    private val probes = Semaphore(MAX_PARALLEL_PROBES)
    private val answering: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** 기기를 마지막으로 확인한 탐색의 번호. */
    private val seenIn = ConcurrentHashMap<String, Int>()

    @Volatile
    private var round = 0
    private var refreshing: Job? = null

    /** 다른 기기의 알림을 듣고, 연결된 네트워크가 바뀔 때마다 다시 찾는다. */
    fun start() {
        if (multicast != null) scope.launch { multicast.listen(::onAnnouncement) }
        scope.launch {
            var known: List<LocalInterface>? = null
            while (true) {
                val current = localInterfaces()
                if (current != known) {
                    known = current
                    refresh()
                }
                delay(INTERFACE_CHECK_INTERVAL)
            }
        }
    }

    /** 기기를 다시 찾는다. 이번에 응답하지 않은 기기는 목록에서 뺀다. */
    @Synchronized
    fun refresh() {
        refreshing?.cancel()
        val current = ++round
        refreshing = scope.launch {
            state.update { it.copy(searching = true) }
            val known = launch { probeKnown() }
            for (wait in ANNOUNCE_DELAYS) {
                delay(wait)
                announce()
            }
            if (mayScan() && current !in seenIn.values) scanSubnets()
            delay(ANSWER_GRACE)
            known.join()
            state.update { now ->
                now.copy(searching = false, devices = now.devices.filter { seenIn[it.fingerprint] == current })
            }
        }
    }

    fun found(device: Device) {
        if (device.fingerprint == self().fingerprint) return
        seenIn[device.fingerprint] = round
        settings.remember(PeerAddress(device.fingerprint, device.host, device.port))
        val known = device.copy(isFavorite = device.fingerprint in settings.current.favorites)
        state.update { now ->
            now.copy(devices = (now.devices.filter { it.fingerprint != known.fingerprint } + known).sortedWith(deviceOrder))
        }
    }

    suspend fun probe(host: String, port: Int, isScan: Boolean = false): Device? =
        probes.withPermit { client.register(host, port, isScan) }?.also(::found)

    /** 화면이 꺼진 폰은 멀티캐스트를 듣지 않으므로 전에 본 주소로 직접 물어서 깨운다. */
    private suspend fun probeKnown() = coroutineScope {
        val listed = state.value.devices.map { it.host to it.port }
        val remembered = settings.current.recentPeers.map { it.host to it.port }
        for ((host, port) in (listed + remembered).toSet()) launch { probe(host, port) }
    }

    private fun announce() {
        val interfaces = localInterfaces()
        val payload = ProtocolJson.encodeToString(self().copy(announce = true)).encodeToByteArray()
        val sent = multicast?.announce(interfaces, payload)
        state.update {
            it.copy(
                network = when {
                    interfaces.isEmpty() -> NetworkStatus.Offline
                    sent == 0 -> NetworkStatus.Blocked
                    else -> NetworkStatus.Ready
                },
            )
        }
    }

    private fun onAnnouncement(sender: InetAddress, text: String) {
        val info = try {
            ProtocolJson.decodeFromString<DeviceInfo>(text)
        } catch (e: IllegalArgumentException) {
            return
        }
        // 암호화를 끈 기기와는 통신하지 않는다.
        if (info.fingerprint == self().fingerprint || info.protocol != "https" || info.port !in 1..65535) return
        val host = sender.hostAddress ?: return
        if (!answering.add(host)) return
        scope.launch {
            try {
                probe(host, info.port)
            } finally {
                answering -= host
            }
        }
    }

    /** 공유기가 멀티캐스트를 막는 경우를 위해 같은 대역의 주소를 하나씩 확인한다. */
    private suspend fun scanSubnets() = coroutineScope {
        for ((_, address) in localInterfaces()) {
            if (!address.isSiteLocalAddress) continue
            val own = address.hostAddress ?: continue
            val prefix = own.substringBeforeLast('.')
            for (last in 1..254) {
                val host = "$prefix.$last"
                if (host != own) launch { probe(host, DEFAULT_PORT, isScan = true) }
            }
        }
    }
}

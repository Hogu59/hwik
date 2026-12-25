package io.github.hogu59.hwik.net

import io.github.hogu59.hwik.protocol.DEFAULT_PORT
import io.github.hogu59.hwik.protocol.MULTICAST_GROUP
import java.io.Closeable
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.net.SocketOption
import java.net.StandardProtocolFamily
import java.net.StandardSocketOptions
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.MembershipKey

private const val MAX_DATAGRAM_BYTES = 64 * 1024

internal data class LocalInterface(val network: NetworkInterface, val address: Inet4Address)

/** 다른 기기와 통신할 수 있는 네트워크. VPN처럼 일대일로 연결된 것은 뺀다. */
internal fun localInterfaces(): List<LocalInterface> =
    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUsable() }.mapNotNull { network ->
        val address = network.inetAddresses.asSequence().filterIsInstance<Inet4Address>().firstOrNull()
        address?.let { LocalInterface(network, it) }
    }

private fun NetworkInterface.isUsable(): Boolean = try {
    isUp && !isLoopback && !isPointToPoint && supportsMulticast()
} catch (e: SocketException) {
    false // 조회하는 사이에 사라졌다.
}

/** UDP 멀티캐스트로 이 기기를 알리고 다른 기기의 알림을 듣는다. */
internal class Multicast : Closeable {
    private val group = InetAddress.getByName(MULTICAST_GROUP)
    private val memberships = HashMap<LocalInterface, MembershipKey>()
    private val channel = DatagramChannel.open(StandardProtocolFamily.INET)

    init {
        try {
            channel.setOption(StandardSocketOptions.SO_REUSEADDR, true)
            channel.reusePort()
            channel.setOption(StandardSocketOptions.IP_MULTICAST_TTL, 1)
            channel.bind(InetSocketAddress(IPV4_ANY, DEFAULT_PORT))
        } catch (e: IOException) {
            channel.close()
            throw e
        }
    }

    /** [close]될 때까지 알림을 받는다. */
    fun listen(onMessage: (sender: InetAddress, text: String) -> Unit) {
        val buffer = ByteBuffer.allocate(MAX_DATAGRAM_BYTES)
        while (true) {
            buffer.clear()
            val sender = try {
                channel.receive(buffer) as InetSocketAddress
            } catch (e: IOException) {
                return
            }
            buffer.flip()
            onMessage(sender.address, Charsets.UTF_8.decode(buffer).toString())
        }
    }

    /** [interfaces]마다 [payload]를 보내고 성공한 개수를 돌려준다. */
    @Synchronized
    fun announce(interfaces: List<LocalInterface>, payload: ByteArray): Int {
        for (gone in memberships.keys - interfaces.toSet()) memberships.remove(gone)?.drop()
        return interfaces.count { local ->
            try {
                if (local !in memberships) memberships[local] = channel.join(group, local.network)
                channel.setOption(StandardSocketOptions.IP_MULTICAST_IF, local.network)
                channel.send(ByteBuffer.wrap(payload), InetSocketAddress(group, DEFAULT_PORT))
                true
            } catch (e: IOException) {
                false
            }
        }
    }

    override fun close() = channel.close()
}

/**
 * 같은 기기의 공식 LocalSend와 포트를 나눠 쓰게 한다.
 *
 * `StandardSocketOptions.SO_REUSEPORT`는 오래된 Android에 없는 필드라 이름으로 찾는다.
 */
private fun DatagramChannel.reusePort() {
    @Suppress("UNCHECKED_CAST")
    val option = supportedOptions().find { it.name() == "SO_REUSEPORT" } as SocketOption<Boolean>? ?: return
    setOption(option, true)
}

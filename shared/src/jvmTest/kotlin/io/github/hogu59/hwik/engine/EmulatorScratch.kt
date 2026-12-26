package io.github.hogu59.hwik.engine

import io.github.hogu59.hwik.DeviceType
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.test.Test

class EmulatorScratch {
    @Test
    fun serve() = runBlocking {
        val root = File("/tmp/hwik-emu").apply { mkdirs() }
        val engine = HwikEngine(
            dataDir = File(root, "host-data"),
            store = FolderStore(File(root, "from-phone").path),
            deviceName = "시험용 Mac",
            deviceModel = "test",
            deviceType = DeviceType.Desktop,
            preferredPort = 53400,
            lanDiscovery = false,
        )
        engine.start()
        ServerSocket(53401, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            while (true) {
                server.accept().use { socket ->
                    val line = socket.getInputStream().bufferedReader().readLine() ?: return@use
                    val argument = line.substringAfter(" ", "").substringAfter("|")
                    val port = line.substringAfter(" ", "").substringBefore("|").toIntOrNull()
                    val target by lazy { engine.state.value.devices.first { it.port == port } }
                    val answer = when (line.substringBefore(' ')) {
                        "connect" -> engine.connect(argument).toString()
                        "send" -> {
                            engine.select(sourcesIn(listOf(File(argument))))
                            engine.send(target)
                            "ok"
                        }
                        "cancel" -> engine.cancel(engine.state.value.transfers.first()).toString()
                        "last" -> engine.state.value.transfers.firstOrNull()?.let { "${it.status} ${it.doneFiles}/${it.fileCount} ${it.failedFiles}" } ?: "none"
                        "stop" -> return@runBlocking
                        else -> "?"
                    }
                    socket.getOutputStream().write((answer + "\n").encodeToByteArray())
                }
            }
        }
    }
}

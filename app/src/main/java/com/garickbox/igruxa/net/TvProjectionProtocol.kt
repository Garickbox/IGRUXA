package com.garickbox.igruxa.net

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import com.garickbox.igruxa.core.ConsoleSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer

data class DiscoveredTv(
    val hostIp: String,
    val deviceName: String,
    val tcpPort: Int = TvProjectionProtocol.TCP_CONTROL_PORT,
    val udpPort: Int = TvProjectionProtocol.UDP_INPUT_PORT
)

object TvProjectionProtocol {
    const val DISCOVERY_PORT = 7854
    const val TCP_CONTROL_PORT = 7855
    const val UDP_INPUT_PORT = 7856

    private const val DISCOVERY_QUERY = "IGRUXA_DISCOVER_V1"
    private const val DISCOVERY_REPLY_PREFIX = "IGRUXA_TV_V1|"
    private const val INPUT_MAGIC_0: Byte = 0x49 // 'I'
    private const val INPUT_MAGIC_1: Byte = 0x47 // 'G'

    fun getLocalIpv4Addresses(): List<String> {
        val result = mutableListOf<String>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        result += addr.hostAddress ?: continue
                    }
                }
            }
        }
        return result
    }

    fun acquireMulticastLock(context: Context): WifiManager.MulticastLock? {
        return runCatching {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifi.createMulticastLock("igruxa_discovery").apply {
                setReferenceCounted(true)
                acquire()
            }
        }.getOrNull()
    }

    suspend fun discoverTvs(timeoutMs: Int = 1400): List<DiscoveredTv> = withContext(Dispatchers.IO) {
        val found = linkedMapOf<String, DiscoveredTv>()
        val socket = DatagramSocket().apply {
            broadcast = true
            soTimeout = 350
        }
        try {
            val payload = DISCOVERY_QUERY.toByteArray(Charsets.UTF_8)
            val targets = buildBroadcastTargets()
            for (addr in targets) {
                runCatching {
                    socket.send(DatagramPacket(payload, payload.size, addr, DISCOVERY_PORT))
                }
            }
            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(512)
            while (System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(packet)
                    val msg = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    if (msg.startsWith(DISCOVERY_REPLY_PREFIX)) {
                        val parts = msg.removePrefix(DISCOVERY_REPLY_PREFIX).split("|")
                        val ip = packet.address.hostAddress ?: continue
                        val name = parts.getOrNull(0)?.ifBlank { "Android TV" } ?: "Android TV"
                        val tcp = parts.getOrNull(1)?.toIntOrNull() ?: TCP_CONTROL_PORT
                        val udp = parts.getOrNull(2)?.toIntOrNull() ?: UDP_INPUT_PORT
                        found[ip] = DiscoveredTv(ip, name, tcp, udp)
                    }
                } catch (_: SocketTimeoutException) {
                    // keep looping until deadline
                }
            }
        } finally {
            socket.close()
        }
        found.values.toList()
    }

    private fun buildBroadcastTargets(): List<InetAddress> {
        val list = mutableListOf(InetAddress.getByName("255.255.255.255"))
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (ifaceAddr in iface.interfaceAddresses) {
                    ifaceAddr.broadcast?.let { list += it }
                }
            }
        }
        return list.distinct()
    }

    fun encodeInputPacket(playerIndex: Int, system: ConsoleSystem, bitmask: Int): ByteArray {
        val buf = ByteBuffer.allocate(8)
        buf.put(INPUT_MAGIC_0)
        buf.put(INPUT_MAGIC_1)
        buf.put(playerIndex.toByte())
        buf.put(system.ordinal.toByte())
        buf.putInt(bitmask)
        return buf.array()
    }

    data class InputFrame(val playerIndex: Int, val systemOrdinal: Int, val bitmask: Int)

    fun decodeInputPacket(data: ByteArray, length: Int): InputFrame? {
        if (length < 8) return null
        if (data[0] != INPUT_MAGIC_0 || data[1] != INPUT_MAGIC_1) return null
        val buf = ByteBuffer.wrap(data, 2, 6)
        val player = buf.get().toInt() and 0xFF
        val sys = buf.get().toInt() and 0xFF
        val mask = buf.getInt()
        return InputFrame(player, sys, mask)
    }

    suspend fun sendRomToTv(
        hostIp: String,
        fileName: String,
        romBytes: ByteArray,
        tcpPort: Int = TCP_CONTROL_PORT
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { socket ->
                socket.connect(java.net.InetSocketAddress(hostIp, tcpPort), 4000)
                socket.soTimeout = 10000
                val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                out.writeInt(0x49475258) // "IGRX"
                out.writeUTF(fileName)
                out.writeInt(romBytes.size)
                out.write(romBytes)
                out.flush()
                val status = input.readUTF()
                if (status != "OK") {
                    error("ТВ отклонил ROM: $status")
                }
            }
        }
    }

    fun startDiscoveryResponder(isAlive: () -> Boolean): Thread {
        return Thread {
            var socket: DatagramSocket? = null
            runCatching {
                socket = DatagramSocket(DISCOVERY_PORT).apply {
                    reuseAddress = true
                    soTimeout = 600
                }
                val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
                val replyBytes = "$DISCOVERY_REPLY_PREFIX$deviceName|$TCP_CONTROL_PORT|$UDP_INPUT_PORT"
                    .toByteArray(Charsets.UTF_8)
                val buf = ByteArray(256)
                while (isAlive()) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket!!.receive(packet)
                        val msg = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        if (msg == DISCOVERY_QUERY) {
                            val reply = DatagramPacket(
                                replyBytes,
                                replyBytes.size,
                                packet.address,
                                packet.port
                            )
                            socket!!.send(reply)
                        }
                    } catch (_: SocketTimeoutException) {
                        // check loop flag
                    }
                }
            }
            runCatching { socket?.close() }
        }.apply {
            name = "igruxa-discovery"
            isDaemon = true
            start()
        }
    }

    fun startTcpRomServer(
        isAlive: () -> Boolean,
        onRomReceived: (fileName: String, bytes: ByteArray) -> Unit
    ): Thread {
        return Thread {
            var server: ServerSocket? = null
            runCatching {
                server = ServerSocket(TCP_CONTROL_PORT).apply {
                    reuseAddress = true
                    soTimeout = 600
                }
                while (isAlive()) {
                    try {
                        val client = server!!.accept()
                        client.use { sock ->
                            sock.soTimeout = 15000
                            val input = DataInputStream(BufferedInputStream(sock.getInputStream()))
                            val output = DataOutputStream(BufferedOutputStream(sock.getOutputStream()))
                            val magic = input.readInt()
                            if (magic != 0x49475258) {
                                output.writeUTF("BAD_MAGIC")
                                output.flush()
                            } else {
                                val fileName = input.readUTF()
                                val size = input.readInt()
                                if (size <= 0 || size > 64 * 1024 * 1024) {
                                    output.writeUTF("INVALID_SIZE")
                                    output.flush()
                                } else {
                                    val bytes = ByteArray(size)
                                    input.readFully(bytes)
                                    onRomReceived(fileName, bytes)
                                    output.writeUTF("OK")
                                    output.flush()
                                }
                            }
                        }
                    } catch (_: SocketTimeoutException) {
                        // poll isAlive
                    }
                }
            }
            runCatching { server?.close() }
        }.apply {
            name = "igruxa-tcp-server"
            isDaemon = true
            start()
        }
    }
}

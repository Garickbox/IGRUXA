package com.garickbox.igruxa.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.garickbox.igruxa.core.ConsoleSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

data class DiscoveredTv(
    val hostIp: String,
    val deviceName: String,
    val tcpPort: Int = TvProjectionProtocol.TCP_CONTROL_PORT,
    val udpPort: Int = TvProjectionProtocol.UDP_INPUT_PORT
)

data class TvServerHealth(
    val discoveryOk: Boolean = false,
    val tcpOk: Boolean = false,
    val udpOk: Boolean = false,
    val nsdOk: Boolean = false,
    val lastError: String? = null
)

data class MirrorStreamSession(
    val title: String,
    val systemId: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val hasAudio: Boolean,
    val sampleRate: Int,
    val channels: Int,
    val socket: Socket,
    val input: DataInputStream,
    val output: DataOutputStream
)

class ManagedSocketLoop(
    private val name: String
) : Closeable {
    @Volatile
    var active = true
        private set

    @Volatile
    private var closeableResource: Closeable? = null
    private var thread: Thread? = null

    fun attachResource(res: Closeable?) {
        closeableResource = res
        if (!active) {
            runCatching { res?.close() }
        }
    }

    fun startLoop(block: (ManagedSocketLoop) -> Unit) {
        thread = Thread {
            block(this)
        }.apply {
            this.name = this@ManagedSocketLoop.name
            isDaemon = true
            start()
        }
    }

    override fun close() {
        active = false
        runCatching { closeableResource?.close() }
        closeableResource = null
        thread?.interrupt()
    }
}

object TvProjectionProtocol {
    const val DISCOVERY_PORT = 7854
    const val TCP_CONTROL_PORT = 7855
    const val UDP_INPUT_PORT = 7856
    const val UDP_REVERSE_INPUT_PORT = 7857
    const val UDP_VIDEO_PORT = 7858
    const val REVERSE_UDP_MAGIC_0: Byte = 0x49 // 'I'
    const val REVERSE_UDP_MAGIC_1: Byte = 0x52 // 'R'

    private const val MAGIC_ROM = 0x49475258 // "IGRX"
    private const val MAGIC_PING = 0x49475049 // "IGPI"
    const val MAGIC_MIRROR = 0x49474D52 // "IGMR"

    // Phone -> TV stream packets (TCP control / UDP video)
    const val PKT_VIDEO_CONFIG: Byte = 1
    const val PKT_VIDEO_FRAME: Byte = 2
    const val PKT_AUDIO_PCM: Byte = 3
    const val PKT_STOP: Byte = 4
    const val PKT_STATE_INFO: Byte = 5
    const val PKT_AUDIO_ADPCM: Byte = 6
    const val PKT_PING: Byte = 7

    // UDP video packet header: MAGIC_UDP_VIDEO (2) + seq (4 LE) + flags (4 LE) + ptsUs (8 LE) + totalLen (4 LE) + fragIdx (4 LE) + fragCount (4 LE)
    const val MAGIC_UDP_VIDEO_0: Byte = 0x49 // 'I'
    const val MAGIC_UDP_VIDEO_1: Byte = 0x56 // 'V'
    const val UDP_VIDEO_HEADER_SIZE = 30
    const val UDP_VIDEO_MAX_PAYLOAD = 1400
    const val UDP_VIDEO_JITTER_FRAMES = 3

    // TV -> Phone reverse control commands over the mirror TCP connection
    const val CMD_CYCLE_SHADER: Byte = 11
    const val CMD_SAVE_STATE_1: Byte = 12
    const val CMD_LOAD_STATE_1: Byte = 13
    const val CMD_RESET_CONSOLE: Byte = 14
    const val CMD_TELEMETRY: Byte = 15
    const val CMD_REMOTE_KEY: Byte = 16
    const val CMD_REMOTE_MOTION: Byte = 17
    const val CMD_TOGGLE_PAUSE_MENU: Byte = 18
    const val CMD_REQUEST_SYNC_FRAME: Byte = 19

    private const val NSD_TYPE = "_igruxa._tcp."
    private const val DISCOVERY_QUERY = "IGRUXA_DISCOVER_V1"
    private const val DISCOVERY_REPLY_PREFIX = "IGRUXA_TV_V1|"
    private const val INPUT_MAGIC_0: Byte = 0x49 // 'I'
    private const val INPUT_MAGIC_1: Byte = 0x47 // 'G'

    fun getLocalIpv4Addresses(): List<String> {
        val result = mutableListOf<String>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { result += it }
                    }
                }
            }
        }
        return result.distinct()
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

    private fun bindUdpSocket(port: Int, timeoutMs: Int): DatagramSocket {
        val sock = DatagramSocket(null)
        sock.reuseAddress = true
        sock.broadcast = true
        sock.soTimeout = timeoutMs
        sock.bind(InetSocketAddress(port))
        return sock
    }

    private fun bindTcpServerSocket(port: Int, timeoutMs: Int): ServerSocket {
        val srv = ServerSocket()
        srv.reuseAddress = true
        srv.soTimeout = timeoutMs
        srv.bind(InetSocketAddress(port))
        return srv
    }

    suspend fun pingTvTcp(
        hostIp: String,
        tcpPort: Int = TCP_CONTROL_PORT,
        timeoutMs: Int = 900
    ): DiscoveredTv? = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(hostIp, tcpPort), timeoutMs)
                sock.soTimeout = timeoutMs
                val out = DataOutputStream(BufferedOutputStream(sock.getOutputStream()))
                val input = DataInputStream(BufferedInputStream(sock.getInputStream()))
                out.writeInt(MAGIC_PING)
                out.flush()
                val reply = input.readUTF()
                parseDiscoveryReply(hostIp, reply)
            }
        }.getOrNull()
    }

    private fun parseDiscoveryReply(ip: String, msg: String): DiscoveredTv? {
        if (!msg.startsWith(DISCOVERY_REPLY_PREFIX)) return null
        val parts = msg.removePrefix(DISCOVERY_REPLY_PREFIX).split("|")
        val name = parts.getOrNull(0)?.ifBlank { "Android TV" } ?: "Android TV"
        val tcp = parts.getOrNull(1)?.toIntOrNull() ?: TCP_CONTROL_PORT
        val udp = parts.getOrNull(2)?.toIntOrNull() ?: UDP_INPUT_PORT
        return DiscoveredTv(ip, name, tcp, udp)
    }

    suspend fun discoverTvs(
        context: Context,
        lastKnownIp: String? = null,
        timeoutMs: Int = 2200
    ): List<DiscoveredTv> = withContext(Dispatchers.IO) {
        val found = java.util.concurrent.ConcurrentHashMap<String, DiscoveredTv>()
        val localIps = getLocalIpv4Addresses().toSet()

        coroutineScope {
            if (!lastKnownIp.isNullOrBlank()) {
                launch {
                    pingTvTcp(lastKnownIp, TCP_CONTROL_PORT, 750)?.let { found[it.hostIp] = it }
                }
            }

            launch {
                runCatching {
                    val sock = DatagramSocket().apply {
                        broadcast = true
                        soTimeout = 280
                    }
                    try {
                        val payload = DISCOVERY_QUERY.toByteArray(Charsets.UTF_8)
                        val targets = buildBroadcastTargets()
                        val deadline = System.currentTimeMillis() + timeoutMs
                        val buf = ByteArray(512)
                        var bursts = 0
                        var nextBurstAt = 0L
                        while (System.currentTimeMillis() < deadline) {
                            val now = System.currentTimeMillis()
                            if (bursts < 4 && now >= nextBurstAt) {
                                for (addr in targets) {
                                    runCatching {
                                        sock.send(DatagramPacket(payload, payload.size, addr, DISCOVERY_PORT))
                                    }
                                }
                                bursts++
                                nextBurstAt = now + 380L
                            }
                            val packet = DatagramPacket(buf, buf.size)
                            try {
                                sock.receive(packet)
                                val msg = String(packet.data, 0, packet.length, Charsets.UTF_8)
                                val ip = packet.address.hostAddress ?: continue
                                parseDiscoveryReply(ip, msg)?.let { found[ip] = it }
                            } catch (_: SocketTimeoutException) {
                            }
                        }
                    } finally {
                        runCatching { sock.close() }
                    }
                }
            }

            launch {
                runNsdDiscovery(context, timeoutMs.toLong()) { host, name, port ->
                    if (host !in localIps) {
                        found.putIfAbsent(host, DiscoveredTv(host, name, port, UDP_INPUT_PORT))
                    }
                }
            }

            launch {
                val bases = localIps
                    .filter { it.count { c -> c == '.' } == 3 }
                    .map { it.substringBeforeLast('.') }
                    .distinct()
                val sem = Semaphore(48)
                val jobs = bases.flatMap { prefix ->
                    (1..254).map { host ->
                        val ip = "$prefix.$host"
                        async {
                            if (ip in localIps || found.containsKey(ip)) return@async
                            sem.withPermit {
                                pingTvTcp(ip, TCP_CONTROL_PORT, 240)?.let { tv ->
                                    found[ip] = tv
                                }
                            }
                        }
                    }
                }
                jobs.awaitAll()
            }
        }

        found.values.sortedBy { it.deviceName }
    }

    private suspend fun runNsdDiscovery(
        context: Context,
        durationMs: Long,
        onFound: (host: String, name: String, port: Int) -> Unit
    ) {
        val nsd = runCatching {
            context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
        }.getOrNull() ?: return

        val active = AtomicBoolean(true)
        val discoveryStarted = AtomicBoolean(false)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                discoveryStarted.set(true)
            }
            override fun onDiscoveryStopped(serviceType: String) {
                discoveryStarted.set(false)
            }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                active.set(false)
                discoveryStarted.set(false)
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                discoveryStarted.set(false)
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!active.get()) return
                runCatching {
                    @Suppress("DEPRECATION")
                    nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, err: Int) {}
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = info.host?.hostAddress ?: return
                            val cleanName = info.serviceName.removePrefix("IGRUXA-").ifBlank { "Android TV" }
                            onFound(host, cleanName, info.port)
                        }
                    })
                }
            }
        }

        runCatching { nsd.discoverServices(NSD_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
        delay(durationMs)
        active.set(false)
        if (discoveryStarted.compareAndSet(true, false)) {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
    }

    fun registerNsdService(
        context: Context,
        onStatus: (ok: Boolean) -> Unit
    ): Closeable {
        val nsd = runCatching {
            context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
        }.getOrNull()
        if (nsd == null) {
            onStatus(false)
            return Closeable {}
        }

        val registered = AtomicBoolean(false)
        val label = "IGRUXA-${Build.MODEL}".take(32)
        val info = NsdServiceInfo().apply {
            serviceName = label
            serviceType = NSD_TYPE
            port = TCP_CONTROL_PORT
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                registered.set(true)
                onStatus(true)
            }
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                onStatus(false)
            }
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                registered.set(false)
            }
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        runCatching {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            onStatus(false)
        }
        return Closeable {
            if (registered.compareAndSet(true, false)) {
                runCatching { nsd.unregisterService(listener) }
            }
        }
    }

    private fun buildBroadcastTargets(): List<InetAddress> {
        val list = mutableListOf(InetAddress.getByName("255.255.255.255"))
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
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

    fun openMirrorHandshake(
        hostIp: String,
        port: Int,
        title: String,
        systemId: String,
        width: Int,
        height: Int,
        fps: Int,
        hasAudio: Boolean,
        sampleRate: Int,
        channels: Int
    ): Triple<Socket, DataInputStream, DataOutputStream> {
        val sock = Socket()
        try {
            sock.tcpNoDelay = true
            sock.sendBufferSize = 24 * 1024
            runCatching { sock.trafficClass = 0x10 } // IPTOS_LOWDELAY
            sock.connect(InetSocketAddress(hostIp, port), 5000)
            sock.soTimeout = 5000
            val out = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 8192))
            val inp = DataInputStream(BufferedInputStream(sock.getInputStream()))
            out.writeInt(MAGIC_MIRROR)
            out.writeUTF(title)
            out.writeUTF(systemId)
            out.writeInt(width)
            out.writeInt(height)
            out.writeInt(fps)
            out.writeBoolean(hasAudio)
            out.writeInt(sampleRate)
            out.writeInt(channels)
            out.flush()
            val ack = inp.readUTF()
            if (ack != "OK") error("ТВ отклонил трансляцию: $ack")
            // Set short read timeout so reverse command listener polls cleanly
            sock.soTimeout = 500
            return Triple(sock, inp, out)
        } catch (t: Throwable) {
            runCatching { sock.close() }
            throw t
        }
    }

    suspend fun sendRomToTv(
        hostIp: String,
        fileName: String,
        romBytes: ByteArray,
        tcpPort: Int = TCP_CONTROL_PORT
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(hostIp, tcpPort), 4000)
                socket.soTimeout = 15000
                val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                out.writeInt(MAGIC_ROM)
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

    fun startDiscoveryResponder(
        onStatus: (ok: Boolean, err: String?) -> Unit
    ): ManagedSocketLoop {
        val loop = ManagedSocketLoop("igruxa-discovery")
        loop.startLoop { self ->
            var attempts = 0
            while (self.active) {
                var socket: DatagramSocket? = null
                try {
                    socket = bindUdpSocket(DISCOVERY_PORT, 600)
                    self.attachResource(socket)
                    attempts = 0
                    onStatus(true, null)

                    val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
                    val replyBytes = "$DISCOVERY_REPLY_PREFIX$deviceName|$TCP_CONTROL_PORT|$UDP_INPUT_PORT"
                        .toByteArray(Charsets.UTF_8)
                    val buf = ByteArray(256)

                    while (self.active) {
                        val packet = DatagramPacket(buf, buf.size)
                        try {
                            socket.receive(packet)
                            val msg = String(packet.data, 0, packet.length, Charsets.UTF_8)
                            if (msg == DISCOVERY_QUERY) {
                                runCatching {
                                    socket.send(
                                        DatagramPacket(
                                            replyBytes,
                                            replyBytes.size,
                                            packet.address,
                                            packet.port
                                        )
                                    )
                                }
                            }
                        } catch (_: SocketTimeoutException) {
                        } catch (_: Exception) {
                            if (!self.active) break
                        }
                    }
                } catch (e: Exception) {
                    if (!self.active) break
                    attempts++
                    onStatus(false, "UDP $DISCOVERY_PORT: ${e.message}")
                    if (attempts > 12) break
                    runCatching { Thread.sleep(350) }
                } finally {
                    runCatching { socket?.close() }
                }
            }
        }
        return loop
    }

    fun startTcpRomServer(
        onStatus: (ok: Boolean, err: String?) -> Unit,
        onRomReceived: (fileName: String, bytes: ByteArray) -> Unit,
        onMirrorStreamConnected: ((MirrorStreamSession) -> Unit)? = null
    ): ManagedSocketLoop {
        val loop = ManagedSocketLoop("igruxa-tcp-server")
        loop.startLoop { self ->
            var attempts = 0
            val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
            val pongMsg = "$DISCOVERY_REPLY_PREFIX$deviceName|$TCP_CONTROL_PORT|$UDP_INPUT_PORT"

            while (self.active) {
                var server: ServerSocket? = null
                try {
                    server = bindTcpServerSocket(TCP_CONTROL_PORT, 600)
                    self.attachResource(server)
                    attempts = 0
                    onStatus(true, null)

                    while (self.active) {
                        var client: Socket? = null
                        var mirrorOwned = false
                        try {
                            client = server.accept()
                            client.tcpNoDelay = true
                            runCatching { client.trafficClass = 0x10 }
                            client.receiveBufferSize = 32 * 1024
                            client.soTimeout = 15000
                            val input = DataInputStream(BufferedInputStream(client.getInputStream(), 8192))
                            val output = DataOutputStream(BufferedOutputStream(client.getOutputStream(), 4096))
                            val magic = input.readInt()
                            when (magic) {
                                MAGIC_PING -> {
                                    output.writeUTF(pongMsg)
                                    output.flush()
                                }
                                MAGIC_ROM -> {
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
                                MAGIC_MIRROR -> {
                                    if (onMirrorStreamConnected == null) {
                                        output.writeUTF("UNSUPPORTED")
                                        output.flush()
                                    } else {
                                        val title = input.readUTF()
                                        val systemId = input.readUTF()
                                        val width = input.readInt().coerceIn(320, 1920)
                                        val height = input.readInt().coerceIn(240, 1080)
                                        val fps = input.readInt().coerceIn(24, 120)
                                        val hasAudio = input.readBoolean()
                                        val sampleRate = input.readInt().coerceIn(16000, 96000)
                                        val channels = input.readInt().coerceIn(1, 2)
                                        output.writeUTF("OK")
                                        output.flush()
                                        mirrorOwned = true
                                        val session = MirrorStreamSession(
                                            title = title,
                                            systemId = systemId,
                                            width = width,
                                            height = height,
                                            fps = fps,
                                            hasAudio = hasAudio,
                                            sampleRate = sampleRate,
                                            channels = channels,
                                            socket = client,
                                            input = input,
                                            output = output
                                        )
                                        Thread {
                                            onMirrorStreamConnected(session)
                                        }.apply {
                                            name = "igruxa-mirror-rx"
                                            isDaemon = true
                                            start()
                                        }
                                    }
                                }
                                else -> {
                                    output.writeUTF("BAD_MAGIC")
                                    output.flush()
                                }
                            }
                        } catch (_: SocketTimeoutException) {
                        } catch (_: Exception) {
                        } finally {
                            if (!mirrorOwned) {
                                runCatching { client?.close() }
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (!self.active) break
                    attempts++
                    onStatus(false, "TCP $TCP_CONTROL_PORT: ${e.message}")
                    if (attempts > 12) break
                    runCatching { Thread.sleep(350) }
                } finally {
                    runCatching { server?.close() }
                }
            }
        }
        return loop
    }

    fun startUdpInputServer(
        onStatus: (ok: Boolean, err: String?) -> Unit,
        onInputFrame: (frame: InputFrame, senderIp: String?) -> Unit
    ): ManagedSocketLoop {
        val loop = ManagedSocketLoop("igruxa-udp-input")
        loop.startLoop { self ->
            var attempts = 0
            while (self.active) {
                var socket: DatagramSocket? = null
                try {
                    socket = bindUdpSocket(UDP_INPUT_PORT, 500)
                    self.attachResource(socket)
                    attempts = 0
                    onStatus(true, null)

                    val buf = ByteArray(64)
                    while (self.active) {
                        val packet = DatagramPacket(buf, buf.size)
                        try {
                            socket.receive(packet)
                            val frame = decodeInputPacket(packet.data, packet.length)
                            if (frame != null) {
                                onInputFrame(frame, packet.address?.hostAddress)
                            }
                        } catch (_: SocketTimeoutException) {
                        } catch (_: Exception) {
                            if (!self.active) break
                        }
                    }
                } catch (e: Exception) {
                    if (!self.active) break
                    attempts++
                    onStatus(false, "UDP $UDP_INPUT_PORT: ${e.message}")
                    if (attempts > 12) break
                    runCatching { Thread.sleep(350) }
                } finally {
                    runCatching { socket?.close() }
                }
            }
        }
        return loop
    }
}

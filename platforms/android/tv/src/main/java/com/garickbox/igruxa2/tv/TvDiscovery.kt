package com.garickbox.igruxa2.tv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.io.Reader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

private const val TAG = "IgruxaTV"

class TvSignalingClient(
    private val socket: Socket,
    private val onMessage: (JSONObject) -> Unit,
    private val onClosed: () -> Unit,
) {
    private val writer = socket.getOutputStream().bufferedWriter()
    private val sender = Executors.newSingleThreadExecutor { Thread(it, "tv-signal-write") }
    private val closed = AtomicBoolean(false)

    fun start() {
        thread(name = "tv-signal-read", isDaemon = true) {
            try {
                socket.getInputStream().bufferedReader().use { reader ->
                    while (true) {
                        val line = readLine(reader) ?: break
                        val msg = runCatching { JSONObject(line) }.getOrNull() ?: continue
                        onMessage(msg)
                    }
                }
            } catch (_: IOException) {
            } finally {
                close()
            }
        }
    }

    private fun readLine(reader: Reader): String? {
        val sb = StringBuilder()
        while (true) {
            val c = reader.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString()
            if (sb.length >= MAX_LINE) throw IOException("line too long")
            sb.append(c.toChar())
        }
    }

    fun send(msg: JSONObject) {
        if (closed.get()) return
        runCatching {
            sender.execute {
                try {
                    writer.write(msg.toString())
                    writer.write("\n")
                    writer.flush()
                } catch (_: IOException) {
                    close()
                }
            }
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { sender.execute { runCatching { socket.close() } } }
        sender.shutdown()
        onClosed()
    }

    companion object {
        private const val MAX_LINE = 64 * 1024

        fun connect(host: String, port: Int, onMessage: (JSONObject) -> Unit, onClosed: () -> Unit): TvSignalingClient {
            if (port !in 1..65535) throw IOException("Некорректный порт: $port")
            val socket = Socket()
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), 5_000)
            return TvSignalingClient(socket, onMessage, onClosed)
        }
    }
}

class TvHostBrowser(
    context: Context,
    private val serviceType: String = TvProtocol.SERVICE_TYPE,
    private val onChange: (List<TvHostInfo>) -> Unit,
) {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val found = LinkedHashMap<String, TvHostInfo>()
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var listener: NsdManager.DiscoveryListener? = null
    private var lock: WifiManager.MulticastLock? = null

    fun start() {
        if (listener != null || nsd == null) return
        lock = runCatching {
            wifi?.createMulticastLock("igruxa-tv-mdns")?.apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, err: Int) { Log.w(TAG, "NSD start failed: $err") }
            override fun onStopDiscoveryFailed(type: String, err: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post { queue.addLast(info); resolveNext() }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                main.post { if (found.remove(info.serviceName) != null) onChange(found.values.toList()) }
            }
        }
        listener = l
        runCatching { nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, l) }
    }

    fun stop() {
        listener?.let { runCatching { nsd?.stopServiceDiscovery(it) } }
        listener = null
        runCatching { lock?.release() }
        lock = null
        queue.clear()
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving || listener == null || nsd == null) return
        val next = queue.removeFirstOrNull() ?: return
        resolving = true
        val rl = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, err: Int) {
                main.post { resolving = false; resolveNext() }
            }
            override fun onServiceResolved(info: NsdServiceInfo) {
                val addr = info.host?.hostAddress
                val game = info.attributes["game"]?.toString(Charsets.UTF_8).orEmpty()
                main.post {
                    resolving = false
                    if (addr != null) {
                        found[info.serviceName] = TvHostInfo(info.serviceName, game, addr, info.port)
                        onChange(found.values.toList())
                    }
                    resolveNext()
                }
            }
        }
        runCatching { nsd.resolveService(next, rl) }.onFailure { resolving = false }
    }
}

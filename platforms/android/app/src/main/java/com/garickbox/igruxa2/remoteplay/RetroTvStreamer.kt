package com.garickbox.igruxa2.remoteplay

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import org.json.JSONObject
import org.webrtc.JavaI420Buffer
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class RetroTvStreamer(
    private val context: Context,
    private val surfaceView: SurfaceView,
    private val gameTitle: String,
    private val onStateChanged: (active: Boolean, status: String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val stopped = AtomicBoolean(false)
    private var server: SignalingServer? = null
    private var advertiser: HostAdvertiser? = null
    private var link: SignalingConnection? = null
    private var rtc: RemotePlayRtc.Factory? = null
    private var peer: PeerConnection? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var captureThread: HandlerThread? = null
    private var copyHandler: Handler? = null
    private var captureRunning = AtomicBoolean(false)
    private var currentPreset = TvQualityPreset.P720
    private var currentFps = 60
    private var currentBuffer = TvBufferMode.LOW_LATENCY

    val isRunning: Boolean get() = !stopped.get() && server != null

    fun start(): String {
        TvStreamQuality.ensureLoaded(context)
        currentPreset = TvStreamQuality.presetState.value
        currentFps = TvStreamQuality.fpsState.intValue
        currentBuffer = TvStreamQuality.bufferState.value
        stopped.set(false)
        val srv = SignalingServer { socket -> acceptClient(socket) }
        if (!srv.start()) {
            onStateChanged(false, "Не удалось открыть порт стрима")
            return "Ошибка порта"
        }
        server = srv
        val adv = HostAdvertiser(context).also { advertiser = it }
        adv.register("IGRUXA (${Build.MODEL})", srv.port, gameTitle, TvProtocol.SERVICE_TYPE)
        val ip = localIpv4(context) ?: "Wi-Fi IP"
        val msg = "ТВ стрим: $ip:${srv.port}"
        onStateChanged(true, msg)
        return msg
    }

    private fun acceptClient(socket: Socket) {
        if (stopped.get()) { runCatching { socket.close() }; return }
        link?.close()
        val conn = SignalingConnection(
            socket = socket,
            onMessage = { msg -> main.post { handleSignal(msg) } },
            onClosed = { main.post { if (!stopped.get()) stopCaptureAndPeer() } },
        )
        link = conn
        conn.start()
    }

    private fun handleSignal(msg: JSONObject) {
        if (stopped.get()) return
        when (msg.optString("t")) {
            "hello" -> startOffer()
            "answer" -> {
                val sdp = msg.optString("sdp")
                if (sdp.isNotBlank()) {
                    peer?.setRemoteDescription(NoopSdp(), SessionDescription(SessionDescription.Type.ANSWER, sdp))
                    startCaptureLoop()
                }
            }
            "setQuality" -> {
                val p = TvQualityPreset.fromId(msg.optString("preset"))
                val f = if (msg.optInt("fps", currentFps) == 30) 30 else 60
                val b = TvBufferMode.fromId(msg.optString("buffer"))
                TvStreamQuality.setPreset(context, p)
                TvStreamQuality.setFps(context, f)
                TvStreamQuality.setBufferMode(context, b)
                applyQuality(p, f, b)
                link?.send(
                    JSONObject()
                        .put("t", "qualityAck")
                        .put("preset", p.id)
                        .put("w", p.width)
                        .put("h", p.height)
                        .put("bitrate", calcBitrate(p, b).max)
                        .put("fps", f)
                        .put("buffer", b.id),
                )
            }
            "bye" -> stopCaptureAndPeer()
        }
    }

    private fun calcBitrate(p: TvQualityPreset, b: TvBufferMode): RemotePlayProtocol.Bitrate {
        val min = if (b == TvBufferMode.SMOOTH) (p.bitrateBps * 4 / 5).coerceAtLeast(1_500_000) else (p.bitrateBps * 3 / 5).coerceAtLeast(1_000_000)
        val start = if (b == TvBufferMode.SMOOTH) p.bitrateBps else (p.bitrateBps * 9 / 10).coerceAtLeast(1_200_000)
        val max = if (b == TvBufferMode.SMOOTH) (p.bitrateBps * 12 / 10).coerceAtMost(24_000_000) else p.bitrateBps
        return RemotePlayProtocol.Bitrate(min, start, max)
    }

    private fun applyQuality(p: TvQualityPreset, f: Int, b: TvBufferMode) {
        currentPreset = p
        currentFps = f
        currentBuffer = b
        val br = calcBitrate(p, b)
        peer?.setBitrate(br.min, br.start, br.max)
        peer?.senders?.firstOrNull { it.track()?.kind() == "video" }?.let { sender ->
            val params = sender.parameters
            params.encodings.forEach {
                it.maxBitrateBps = br.max
                it.maxFramerate = currentFps
            }
            sender.setParameters(params)
        }
    }

    private fun startOffer() {
        stopCaptureAndPeer()
        val created = RemotePlayRtc.createFactory(context).also { rtc = it }
        val src = created.factory.createVideoSource(false).also { videoSource = it }
        val track = created.factory.createVideoTrack("retro_tv_video", src).also { videoTrack = it }
        val pc = created.factory.createPeerConnection(RemotePlayRtc.configuration(dscp = true), PeerObserverAdapter()) ?: return
        peer = pc
        pc.addTrack(track, listOf("retro_tv"))
        val br = calcBitrate(currentPreset, currentBuffer)
        pc.setBitrate(br.min, br.start, br.max)
        val constraints = MediaConstraints()
        pc.createOffer(object : NoopSdp() {
            override fun onCreateSuccess(desc: SessionDescription?) {
                val offer = desc ?: return
                pc.setLocalDescription(object : NoopSdp() {
                    override fun onSetSuccess() {
                        main.postDelayed({
                            if (stopped.get() || peer !== pc) return@postDelayed
                            val local = pc.localDescription ?: return@postDelayed
                            link?.send(
                                RemotePlayRtc.sdpMessage("offer", local)
                                    .put("v", RemotePlayProtocol.VERSION)
                                    .put("game", gameTitle.take(80))
                                    .put("host", Build.MODEL),
                            )
                        }, 1_200)
                    }
                }, offer)
            }
        }, constraints)
    }

    private fun startCaptureLoop() {
        if (captureRunning.getAndSet(true)) return
        val ht = HandlerThread("retro-tv-copy").also { it.start(); captureThread = it }
        val handler = Handler(ht.looper).also { copyHandler = it }
        thread(name = "retro-tv-frames", isDaemon = true) {
            var bmp: Bitmap? = null
            var argb = IntArray(0)
            try {
                while (captureRunning.get() && !stopped.get()) {
                    val startMs = SystemClock.elapsedRealtime()
                    val w = ((currentPreset.width.coerceIn(320, 1920)) / 2) * 2
                    val h = ((currentPreset.height.coerceIn(180, 1080)) / 2) * 2
                    if (bmp == null || bmp.width != w || bmp.height != h) {
                        bmp?.recycle()
                        bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        argb = IntArray(w * h)
                    }
                    val target = bmp ?: break
                    val latch = CountDownLatch(1)
                    var ok = false
                    if (surfaceView.holder.surface?.isValid == true) {
                        runCatching {
                            PixelCopy.request(surfaceView, target, { code ->
                                ok = (code == PixelCopy.SUCCESS)
                                latch.countDown()
                            }, handler)
                        }.onFailure { latch.countDown() }
                        latch.await(120, TimeUnit.MILLISECONDS)
                    }
                    if (ok && captureRunning.get()) {
                        target.getPixels(argb, 0, w, 0, 0, w, h)
                        val i420 = argbToI420(argb, w, h)
                        val frame = VideoFrame(i420, 0, TimeUnit.MILLISECONDS.toNanos(startMs))
                        videoSource?.capturerObserver?.onFrameCaptured(frame)
                        frame.release()
                    }
                    val interval = 1000L / currentFps.coerceIn(15, 60)
                    val spent = SystemClock.elapsedRealtime() - startMs
                    if (spent < interval) Thread.sleep(interval - spent)
                }
            } catch (_: Throwable) {
            } finally {
                bmp?.recycle()
                captureRunning.set(false)
            }
        }
    }

    private fun argbToI420(argb: IntArray, w: Int, h: Int): JavaI420Buffer {
        val buf = JavaI420Buffer.allocate(w, h)
        val yBuf = buf.dataY
        val uBuf = buf.dataU
        val vBuf = buf.dataV
        val yStride = buf.strideY
        val uStride = buf.strideU
        val vStride = buf.strideV
        var idx = 0
        for (j in 0 until h) {
            val yRow = j * yStride
            val uvRow = (j shr 1)
            for (i in 0 until w) {
                val px = argb[idx++]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                yBuf.put(yRow + i, y.coerceIn(0, 255).toByte())
                if ((j and 1) == 0 && (i and 1) == 0) {
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    val col = i shr 1
                    uBuf.put(uvRow * uStride + col, u.coerceIn(0, 255).toByte())
                    vBuf.put(uvRow * vStride + col, v.coerceIn(0, 255).toByte())
                }
            }
        }
        return buf
    }

    private fun stopCaptureAndPeer() {
        captureRunning.set(false)
        captureThread?.quitSafely(); captureThread = null; copyHandler = null
        runCatching { videoTrack?.dispose() }; videoTrack = null
        runCatching { videoSource?.dispose() }; videoSource = null
        runCatching { peer?.close(); peer?.dispose() }; peer = null
        runCatching { rtc?.dispose() }; rtc = null
    }

    fun stop() {
        if (stopped.getAndSet(true)) return
        runCatching { link?.send(JSONObject().put("t", "bye")) }
        runCatching { link?.close() }; link = null
        stopCaptureAndPeer()
        runCatching { advertiser?.unregister() }; advertiser = null
        runCatching { server?.stop() }; server = null
        main.post { onStateChanged(false, "Остановлен") }
    }

    private open class NoopSdp : org.webrtc.SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }
}

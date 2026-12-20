package com.garickbox.igruxa2.remoteplay

import android.content.Context
import android.graphics.Bitmap
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.JavaI420Buffer
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.RtpParameters
import org.webrtc.RtpTransceiver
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
    private val onAudioStatus: (String) -> Unit = {},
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
    private var audioChannel: DataChannel? = null
    private var gather: GatherWait? = null
    private var captureThread: HandlerThread? = null
    private var copyHandler: Handler? = null
    private var audioCapturer: RetroAudioCapturer? = null
    @Volatile private var projection: MediaProjection? = null
    private var captureRunning = AtomicBoolean(false)
    @Volatile private var currentPreset = TvQualityPreset.P720
    @Volatile private var currentFps = 60
    @Volatile private var currentBuffer = TvBufferMode.LOW_LATENCY

    var pairingUri: String? = null
        private set
    private var activeToken = ""

    val isRunning: Boolean get() = !stopped.get() && server != null

    fun start(): String {
        TvStreamQuality.ensureLoaded(context)
        currentPreset = TvStreamQuality.presetState.value
        currentFps = TvStreamQuality.fpsState.intValue
        currentBuffer = TvStreamQuality.bufferState.value
        stopped.set(false)
        activeToken = TvProtocol.generateToken()
        val srv = SignalingServer { socket -> acceptClient(socket) }
        if (!srv.start()) {
            onStateChanged(false, "Не удалось открыть порт стрима")
            return "Ошибка порта"
        }
        server = srv
        val adv = HostAdvertiser(context).also { advertiser = it }
        adv.register("IGRUXA-${Build.MODEL}", srv.port, gameTitle, TvProtocol.SERVICE_TYPE)
        val ip = localIpv4(context) ?: "Wi-Fi IP"
        pairingUri = TvProtocol.buildPairingUri(ip, srv.port, gameTitle, activeToken)
        val msg = "ТВ стрим: $ip:${srv.port}"
        onStateChanged(true, msg)
        return msg
    }

    fun attachAudioProjection(mediaProjection: MediaProjection) {
        if (stopped.get()) {
            runCatching { mediaProjection.stop() }
            return
        }
        stopAudioCapturer()
        runCatching { projection?.stop() }
        projection = mediaProjection
        if (captureRunning.get() && audioChannel != null) {
            startAudioCapturer(mediaProjection)
        } else {
            onAudioStatus("Звук на ТВ: готов (подключите ТВ)")
        }
    }

    fun applyLiveQuality(preset: TvQualityPreset, fps: Int, buffer: TvBufferMode) {
        TvStreamQuality.setPreset(context, preset)
        TvStreamQuality.setFps(context, fps)
        TvStreamQuality.setBufferMode(context, buffer)
        applyQuality(preset, fps, buffer)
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
            "hello" -> {
                val clientToken = msg.optString("token")
                if (clientToken.isNotEmpty() && activeToken.isNotEmpty() && clientToken != activeToken) {
                    link?.sendAndClose(RemotePlayRtc.bye("denied"))
                    return
                }
                startOffer()
            }
            "answer" -> {
                val sdp = msg.optString("sdp")
                val pc = peer ?: return
                if (sdp.isNotBlank()) {
                    pc.setRemoteDescription(
                        SdpAdapter { err -> main.post { onStateChanged(true, "Ошибка WebRTC: $err") } },
                        SessionDescription(SessionDescription.Type.ANSWER, sdp),
                    )
                }
            }
            "setQuality" -> {
                val p = TvQualityPreset.fromId(msg.optString("preset"))
                val f = if (msg.optInt("fps", currentFps) == 30) 30 else 60
                val b = TvBufferMode.fromId(msg.optString("buffer"))
                applyLiveQuality(p, f, b)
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
        val max = if (b == TvBufferMode.SMOOTH) (p.bitrateBps * 12 / 10).coerceAtMost(36_000_000) else p.bitrateBps
        return RemotePlayProtocol.Bitrate(min, start, max)
    }

    private fun applyQuality(p: TvQualityPreset, f: Int, b: TvBufferMode) {
        currentPreset = p
        currentFps = if (f == 30) 30 else 60
        currentBuffer = b
        val br = calcBitrate(p, b)
        peer?.setBitrate(br.min, br.start, br.max)
        peer?.senders?.firstOrNull { it.track()?.kind() == "video" }?.let { sender ->
            val params = sender.parameters
            params.degradationPreference = RtpParameters.DegradationPreference.DISABLED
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
        val wait = GatherWait(main, 3_000) {
            if (stopped.get()) return@GatherWait
            val local = peer?.localDescription ?: return@GatherWait
            link?.send(
                RemotePlayRtc.sdpMessage("offer", local)
                    .put("v", RemotePlayProtocol.VERSION)
                    .put("game", gameTitle.take(80))
                    .put("host", Build.MODEL),
            )
        }
        gather = wait

        val pc = created.factory.createPeerConnection(RemotePlayRtc.configuration(dscp = true), object : PeerObserverAdapter() {
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                if (state == PeerConnection.IceGatheringState.COMPLETE) wait.gatheringComplete()
            }
            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                main.post {
                    when (newState) {
                        PeerConnection.PeerConnectionState.CONNECTED -> {
                            onStateChanged(true, "✓ ТВ подключён")
                            startCaptureLoop()
                            projection?.let { startAudioCapturer(it) }
                            RemotePlayRtc.prioritizeStreamThreads()
                        }
                        PeerConnection.PeerConnectionState.FAILED,
                        PeerConnection.PeerConnectionState.CLOSED -> {
                            stopCaptureAndPeer()
                            if (!stopped.get()) {
                                val ip = localIpv4(context) ?: "Wi-Fi IP"
                                val port = server?.port ?: RemotePlayProtocol.PORT
                                onStateChanged(true, "ТВ стрим: $ip:$port")
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }) ?: return
        peer = pc

        val src = created.factory.createVideoSource(false).also { videoSource = it }
        val track = created.factory.createVideoTrack("retro_tv_video", src).also { videoTrack = it }
        val transceiver = pc.addTransceiver(
            track,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, listOf("retro_tv")),
        )
        RemotePlayRtc.restrictCodecs(created.factory, transceiver)

        val audioInit = DataChannel.Init().apply {
            ordered = false
            maxRetransmits = 0
        }
        audioChannel = pc.createDataChannel(RemotePlayProtocol.CHANNEL_AUDIO, audioInit)

        val br = calcBitrate(currentPreset, currentBuffer)
        pc.setBitrate(br.min, br.start, br.max)
        applyQuality(currentPreset, currentFps, currentBuffer)

        pc.createOffer(object : SdpAdapter({ err -> main.post { onStateChanged(true, "Ошибка offer: $err") } }) {
            override fun onCreateSuccess(desc: SessionDescription) {
                pc.setLocalDescription(object : SdpAdapter({ err -> main.post { onStateChanged(true, "Ошибка SDP: $err") } }) {
                    override fun onSetSuccess() = wait.localDescriptionSet()
                }, desc)
            }
        }, MediaConstraints())
    }

    private fun startAudioCapturer(mp: MediaProjection) {
        stopAudioCapturer()
        audioCapturer = RetroAudioCapturer(
            projection = mp,
            channelProvider = { audioChannel },
            onStatus = { status -> main.post { onAudioStatus(status) } },
        ).also { it.start() }
    }

    private fun stopAudioCapturer() {
        audioCapturer?.stop()
        audioCapturer = null
    }

    private fun startCaptureLoop() {
        if (captureRunning.getAndSet(true)) return
        val ht = HandlerThread("retro-tv-copy").also { it.start(); captureThread = it }
        val handler = Handler(ht.looper).also { copyHandler = it }
        val observer = videoSource?.capturerObserver
        observer?.onCapturerStarted(true)
        thread(name = "rp-video", isDaemon = true) {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
            var bmp: Bitmap? = null
            var argb = IntArray(0)
            var yRow = ByteArray(0)
            var uRow = ByteArray(0)
            var vRow = ByteArray(0)
            try {
                while (captureRunning.get() && !stopped.get()) {
                    val startMs = SystemClock.elapsedRealtime()
                    val w = ((currentPreset.width.coerceIn(320, 2560)) / 2) * 2
                    val h = ((currentPreset.height.coerceIn(180, 1440)) / 2) * 2
                    if (bmp == null || bmp.width != w || bmp.height != h) {
                        bmp?.recycle()
                        bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        argb = IntArray(w * h)
                        yRow = ByteArray(w)
                        uRow = ByteArray(w / 2)
                        vRow = ByteArray(w / 2)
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
                        latch.await(150, TimeUnit.MILLISECONDS)
                    }
                    if (ok && captureRunning.get()) {
                        target.getPixels(argb, 0, w, 0, 0, w, h)
                        val i420 = argbToI420Fast(argb, w, h, yRow, uRow, vRow)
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
                runCatching { observer?.onCapturerStopped() }
                bmp?.recycle()
                captureRunning.set(false)
            }
        }
    }

    // Row-buffered bulk writes avoid ~1.38M per-byte JNI ByteBuffer.put(idx, b) calls per frame at 720p.
    private fun argbToI420Fast(
        argb: IntArray,
        w: Int,
        h: Int,
        yRow: ByteArray,
        uRow: ByteArray,
        vRow: ByteArray,
    ): JavaI420Buffer {
        val buf = JavaI420Buffer.allocate(w, h)
        val yBuf = buf.dataY
        val uBuf = buf.dataU
        val vBuf = buf.dataV
        val yStride = buf.strideY
        val uStride = buf.strideU
        val vStride = buf.strideV
        val halfW = w shr 1
        var srcIdx = 0
        for (j in 0 until h) {
            val isEvenRow = (j and 1) == 0
            for (i in 0 until w) {
                val px = argb[srcIdx++]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                var y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                if (y < 0) y = 0 else if (y > 255) y = 255
                yRow[i] = y.toByte()
                if (isEvenRow && (i and 1) == 0) {
                    var u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    var v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    if (u < 0) u = 0 else if (u > 255) u = 255
                    if (v < 0) v = 0 else if (v > 255) v = 255
                    val col = i shr 1
                    uRow[col] = u.toByte()
                    vRow[col] = v.toByte()
                }
            }
            yBuf.position(j * yStride)
            yBuf.put(yRow, 0, w)
            if (isEvenRow) {
                val uvIdx = j shr 1
                uBuf.position(uvIdx * uStride)
                uBuf.put(uRow, 0, halfW)
                vBuf.position(uvIdx * vStride)
                vBuf.put(vRow, 0, halfW)
            }
        }
        return buf
    }

    private fun stopCaptureAndPeer() {
        gather?.cancel(); gather = null
        stopAudioCapturer()
        captureRunning.set(false)
        captureThread?.quitSafely(); captureThread = null; copyHandler = null
        runCatching {
            audioChannel?.takeIf { it.state() == DataChannel.State.OPEN }
                ?.send(DataChannel.Buffer(RemotePlayProtocol.encodeBye(), true))
        }
        runCatching { audioChannel?.dispose() }; audioChannel = null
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
        runCatching { projection?.stop() }; projection = null
        RetroCaptureService.stop(context)
        runCatching { advertiser?.unregister() }; advertiser = null
        runCatching { server?.stop() }; server = null
        pairingUri = null
        activeToken = ""
        main.post { onStateChanged(false, "Остановлен") }
    }
}

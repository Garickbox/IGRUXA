package com.garickbox.igruxa2.tv

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RendererCommon
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import kotlin.concurrent.thread

class TvRtcSession(
    private val context: Context,
    private val onStatus: (String) -> Unit,
    private val onVideoView: (SurfaceViewRenderer?) -> Unit,
    private val onConnectedHost: (String?) -> Unit,
    private val onStats: (String) -> Unit = {},
    private val initial: TvSettings = TvSettings(),
) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = TvAudioOut()
    private val opus = TvOpusIn(audio)
    private var renderer: SurfaceViewRenderer? = null
    private var videoTrack: VideoTrack? = null
    private var peer: PeerConnection? = null
    private var factory: PeerConnectionFactory? = null
    private var audioMod: JavaAudioDeviceModule? = null
    private var signal: TvSignalingClient? = null
    private var gatherSent = false
    private var gatherTask: Runnable? = null
    @Volatile private var closed = false
    @Volatile private var lastRes = ""
    @Volatile private var ackMbps = ""
    @Volatile private var ackTag = ""
    private val shaderState = TvShaderState(initial.shader, initial.strength)
    private var currentPreset = initial.preset
    private var currentFps = initial.fps
    private var currentZoom = initial.zoom
    private var currentBuffer = initial.buffer

    fun connect(host: String, port: Int, token: String, label: String) {
        closed = false
        gatherSent = false
        onStatus("Подключение к $host:$port...")
        initRenderer()
        thread(name = "tv-connect", isDaemon = true) {
            try {
                val client = TvSignalingClient.connect(
                    host, port,
                    onMessage = { msg -> main.post { onSignal(msg, label) } },
                    onClosed = { main.post { if (!closed) onStatus("Соединение закрыто") } },
                )
                if (closed) { client.close(); return@thread }
                signal = client
                client.start()
                client.send(
                    JSONObject()
                        .put("t", "hello")
                        .put("v", TvProtocol.VERSION)
                        .put("name", "TV (${Build.MODEL})")
                        .put("mode", "tv")
                        .put("token", token)
                        .put("qos", true),
                )
            } catch (t: Throwable) {
                main.post { onStatus("Ошибка подключения: ${t.message}") }
            }
        }
    }

    fun setZoomMode(mode: TvZoomMode) {
        currentZoom = mode
        val r = renderer ?: return
        when (mode) {
            TvZoomMode.FIT -> {
                r.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                r.scaleX = 1f; r.scaleY = 1f
            }
            TvZoomMode.FILL -> {
                r.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                r.scaleX = 1f; r.scaleY = 1f
            }
            TvZoomMode.ZOOM -> {
                r.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                r.scaleX = 1.18f; r.scaleY = 1.18f
            }
        }
    }

    fun setShader(mode: TvShaderMode, strength: TvShaderStrength) {
        shaderState.mode = mode
        shaderState.strength = strength
        pushStats()
    }

    fun setBufferMode(mode: TvBufferMode) {
        currentBuffer = mode
        audio.setBufferMs(mode.maxAudioMs)
        sendQuality(currentPreset, currentFps, mode)
    }

    fun sendQuality(preset: TvQualityPreset, fps: Int, buffer: TvBufferMode = currentBuffer) {
        currentPreset = preset
        currentFps = if (fps == 30) 30 else 60
        currentBuffer = buffer
        signal?.send(
            JSONObject()
                .put("t", "setQuality")
                .put("preset", preset.id)
                .put("w", preset.width)
                .put("h", preset.height)
                .put("bitrate", preset.bitrateBps)
                .put("fps", currentFps)
                .put("buffer", buffer.id),
        )
        pushStats()
    }

    private fun pushStats() {
        val res = lastRes.ifBlank { "${currentPreset.width}×${currentPreset.height}" }
        val ratePart = if (ackMbps.isNotBlank()) " · $ackMbps" else ""
        val shPart = if (shaderState.mode != TvShaderMode.OFF) " · ${shaderState.mode.label}(${shaderState.strength.label})" else ""
        val ackPart = if (ackTag.isNotBlank()) " · $ackTag" else ""
        main.post { onStats("$res · $currentFps FPS$ratePart · ${currentBuffer.label}$shPart$ackPart") }
    }

    private fun initRenderer() {
        audio.setBufferMs(currentBuffer.maxAudioMs)
        val view = SurfaceViewRenderer(context).apply {
            init(
                eglBase.eglBaseContext,
                object : RendererCommon.RendererEvents {
                    override fun onFirstFrameRendered() {}
                    override fun onFrameResolutionChanged(w: Int, h: Int, rot: Int) {
                        lastRes = "${w}×${h}"
                        pushStats()
                    }
                },
                EglBase.CONFIG_PLAIN,
                TvShaderDrawer(shaderState),
            )
            setEnableHardwareScaler(true)
        }
        renderer = view
        setZoomMode(currentZoom)
        onVideoView(view)
    }

    private fun onSignal(msg: JSONObject, label: String) {
        if (closed) return
        when (msg.optString("t")) {
            "offer" -> answerOffer(msg.optString("sdp"), label)
            "qualityAck" -> {
                val w = msg.optInt("w", 0)
                val h = msg.optInt("h", 0)
                val bps = msg.optInt("bitrate", 0)
                val fps = msg.optInt("fps", currentFps)
                if (w > 0 && h > 0) lastRes = "${w}×${h}"
                currentFps = if (fps == 30) 30 else 60
                if (bps > 0) ackMbps = String.format("%.1f Mbps", bps / 1_000_000f)
                ackTag = "OK"
                pushStats()
            }
            "bye" -> close()
        }
    }

    private fun answerOffer(sdp: String, label: String) {
        if (sdp.isBlank() || peer != null) return
        ensureInitialized(context.applicationContext)
        val adm = JavaAudioDeviceModule.builder(context.applicationContext).createAudioDeviceModule().also { audioMod = it }
        val pcf = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
            .also { factory = it }

        val cfg = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
        }
        val pc = pcf.createPeerConnection(cfg, object : PeerConnection.Observer {
            override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {}
            override fun onIceConnectionReceivingChange(b: Boolean) {}
            override fun onIceCandidate(c: IceCandidate?) {}
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
            override fun onAddStream(s: MediaStream?) {}
            override fun onRemoveStream(s: MediaStream?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(r: RtpReceiver?, s: Array<out MediaStream>?) {}
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {
                if (s == PeerConnection.IceGatheringState.COMPLETE) sendAnswer()
            }
            override fun onDataChannel(ch: DataChannel) {
                if (ch.label() != TvProtocol.CHANNEL_AUDIO) return
                ch.registerObserver(object : DataChannel.Observer {
                    override fun onBufferedAmountChange(prev: Long) {}
                    override fun onStateChange() {}
                    override fun onMessage(buf: DataChannel.Buffer) {
                        val data = buf.data
                        if (TvProtocol.isBye(data)) { main.post { close() }; return }
                        TvProtocol.decodeOpus(data)?.let { opus.offer(it); return }
                        TvProtocol.decodeAudio(data)?.let { audio.enqueue(it) }
                    }
                })
            }
            override fun onTrack(t: RtpTransceiver) {
                val track = t.receiver.track() as? VideoTrack ?: return
                main.post {
                    if (closed) return@post
                    videoTrack = track
                    renderer?.let(track::addSink)
                    onConnectedHost(label)
                    main.postDelayed({ if (!closed) sendQuality(currentPreset, currentFps, currentBuffer) }, 450)
                }
            }
            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                if (newState == PeerConnection.PeerConnectionState.FAILED || newState == PeerConnection.PeerConnectionState.CLOSED) {
                    main.post { close() }
                }
            }
        }) ?: return
        peer = pc
        val fail: (String) -> Unit = { err -> main.post { onStatus("WebRTC: $err") } }
        pc.setRemoteDescription(SimpleSdp(fail) {
            pc.createAnswer(SimpleSdp(fail, onCreate = { desc ->
                if (desc != null) {
                    pc.setLocalDescription(SimpleSdp(fail) {
                        val task = Runnable { sendAnswer() }.also { gatherTask = it }
                        main.postDelayed(task, 3_500)
                    }, desc)
                }
            }), MediaConstraints())
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    private fun sendAnswer() {
        if (gatherSent || closed) return
        val desc = peer?.localDescription ?: return
        gatherSent = true
        gatherTask?.let(main::removeCallbacks)
        val audioFmt = if (TvOpusIn.opusSupported()) "opus" else "pcm"
        signal?.send(
            JSONObject()
                .put("t", "answer")
                .put("sdp", desc.description)
                .put("v", TvProtocol.VERSION)
                .put("name", "TV (${Build.MODEL})")
                .put("audio", audioFmt),
        )
    }

    fun close() {
        closed = true
        gatherTask?.let(main::removeCallbacks); gatherTask = null
        signal?.close(); signal = null
        videoTrack = null
        renderer?.let { runCatching { it.release() } }; renderer = null
        peer?.close(); peer?.dispose(); peer = null
        factory?.dispose(); factory = null
        audioMod?.release(); audioMod = null
        opus.stop()
        audio.stop()
        onVideoView(null)
        onConnectedHost(null)
    }

    private class SimpleSdp(
        private val onErr: (String) -> Unit,
        private val onCreate: ((SessionDescription?) -> Unit)? = null,
        private val onOk: (() -> Unit)? = null,
    ) : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription?) { onCreate?.invoke(desc) }
        override fun onSetSuccess() { onOk?.invoke() }
        override fun onCreateFailure(err: String?) { onErr(err ?: "create failed") }
        override fun onSetFailure(err: String?) { onErr(err ?: "set failed") }
    }

    companion object {
        private const val FIELD_TRIALS =
            "WebRTC-ForcePlayoutDelay/min_ms:0,max_ms:100/" +
                "WebRTC-ForceSendPlayoutDelay/min_ms:0,max_ms:100/" +
                "WebRTC-ZeroPlayoutDelay/min_pacing:12ms,max_decode_queue_size:2/" +
                "WebRTC-FrameDropper/Disabled/" +
                "WebRTC-CongestionWindow/Disabled/"
        @Volatile private var initialized = false
        val eglBase: EglBase by lazy { EglBase.create() }

        @Synchronized
        fun ensureInitialized(appCtx: Context) {
            if (initialized) return
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(appCtx)
                    .setFieldTrials(FIELD_TRIALS)
                    .createInitializationOptions(),
            )
            initialized = true
        }
    }
}

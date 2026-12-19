package com.garickbox.igruxa2.ui.tv

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import com.garickbox.igruxa2.remoteplay.AudioOut
import com.garickbox.igruxa2.remoteplay.GatherWait
import com.garickbox.igruxa2.remoteplay.MessageObserver
import com.garickbox.igruxa2.remoteplay.OpusDecoder
import com.garickbox.igruxa2.remoteplay.OpusIn
import com.garickbox.igruxa2.remoteplay.PeerObserverAdapter
import com.garickbox.igruxa2.remoteplay.RemotePlayProtocol
import com.garickbox.igruxa2.remoteplay.RemotePlayRtc
import com.garickbox.igruxa2.remoteplay.SdpAdapter
import com.garickbox.igruxa2.remoteplay.SignalingConnection
import org.json.JSONObject
import org.webrtc.ArmsxVideoOutput
import org.webrtc.DataChannel
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.RendererCommon
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import kotlin.concurrent.thread

internal class TvStreamSession(
    private val context: Context,
    private val onStatus: (String) -> Unit,
    private val onVideoView: (View?) -> Unit,
    private val onAspect: (Float) -> Unit,
    private val onConnectedHost: (String?) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = AudioOut()
    private val opusIn = OpusIn(audio)
    private var output: ArmsxVideoOutput? = null
    private var renderer: SurfaceViewRenderer? = null
    private var videoTrack: VideoTrack? = null
    private var peer: PeerConnection? = null
    private var rtc: RemotePlayRtc.Factory? = null
    private var signal: SignalingConnection? = null
    private var gather: GatherWait? = null
    @Volatile private var closed = false

    fun connect(host: String, port: Int, token: String, label: String) {
        closed = false
        onStatus("Подключение к $host:$port...")
        initVideoSurface()
        thread(name = "tv-signal", isDaemon = true) {
            try {
                val conn = SignalingConnection.connect(
                    host, port,
                    onMessage = { msg -> main.post { onSignalMessage(msg, label) } },
                    onClosed = { main.post { if (!closed) onStatus("Соединение с хостом закрыто") } },
                )
                if (closed) { conn.close(); return@thread }
                signal = conn
                conn.start()
                conn.send(
                    JSONObject()
                        .put("t", "hello")
                        .put("v", RemotePlayProtocol.VERSION)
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

    private fun initVideoSurface() {
        if (ArmsxVideoOutput.available()) {
            val out = ArmsxVideoOutput(object : ArmsxVideoOutput.Listener {
                override fun onFirstFrame() {}
                override fun onVideoSize(width: Int, height: Int) {
                    if (width > 0 && height > 0) main.post { onAspect(width.toFloat() / height.toFloat()) }
                }
                override fun onFallback() { main.post { switchToRenderer() } }
            })
            output = out
            val sv = SurfaceView(context).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) = out.setSurface(h.surface)
                    override fun surfaceChanged(h: SurfaceHolder, fmt: Int, w: Int, ht: Int) = out.setSurface(h.surface)
                    override fun surfaceDestroyed(h: SurfaceHolder) = out.setSurface(null)
                })
            }
            onVideoView(sv)
        } else {
            switchToRenderer()
        }
    }

    private fun switchToRenderer() {
        if (renderer != null || closed) return
        val view = SurfaceViewRenderer(context).apply {
            init(RemotePlayRtc.eglBase.eglBaseContext, object : RendererCommon.RendererEvents {
                override fun onFirstFrameRendered() {}
                override fun onFrameResolutionChanged(w: Int, h: Int, rot: Int) {
                    if (w > 0 && h > 0) main.post { onAspect(if (rot % 180 == 0) w.toFloat() / h else h.toFloat() / w) }
                }
            })
            setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
            setEnableHardwareScaler(true)
        }
        renderer = view
        videoTrack?.addSink(view)
        onVideoView(view)
    }

    private fun onSignalMessage(msg: JSONObject, label: String) {
        if (closed) return
        when (msg.optString("t")) {
            "offer" -> answerOffer(msg.optString("sdp"), label)
            "qualityAck" -> Unit
            "bye" -> close()
        }
    }

    private fun answerOffer(sdp: String, label: String) {
        if (sdp.isBlank() || peer != null) return
        val created = RemotePlayRtc.createFactory(context, output).also { rtc = it }
        val audioFmt = if (OpusDecoder.available()) "opus" else "pcm"
        val wait = GatherWait(main, 4_000) {
            peer?.localDescription?.let { desc ->
                signal?.send(
                    RemotePlayRtc.sdpMessage("answer", desc)
                        .put("v", RemotePlayProtocol.VERSION)
                        .put("name", "TV (${Build.MODEL})")
                        .put("audio", audioFmt),
                )
            }
        }
        gather = wait

        val pc = created.factory.createPeerConnection(RemotePlayRtc.configuration(dscp = true), object : PeerObserverAdapter() {
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {
                if (s == PeerConnection.IceGatheringState.COMPLETE) wait.gatheringComplete()
            }
            override fun onDataChannel(ch: DataChannel) {
                if (ch.label() != RemotePlayProtocol.CHANNEL_AUDIO) return
                ch.registerObserver(MessageObserver { buf ->
                    val data = buf.data
                    if (RemotePlayProtocol.isBye(data)) { main.post { close() }; return@MessageObserver }
                    RemotePlayProtocol.decodeOpus(data)?.let { opusIn.offer(it); return@MessageObserver }
                    RemotePlayProtocol.decodeAudio(data)?.let { audio.enqueue(it) }
                })
            }
            override fun onTrack(t: RtpTransceiver) {
                val track = t.receiver.track() as? VideoTrack ?: return
                main.post {
                    if (closed) return@post
                    videoTrack = track
                    renderer?.let(track::addSink)
                    onConnectedHost(label)
                }
            }
            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                if (newState == PeerConnection.PeerConnectionState.CONNECTED) {
                    RemotePlayRtc.prioritizeStreamThreads()
                } else if (newState == PeerConnection.PeerConnectionState.FAILED || newState == PeerConnection.PeerConnectionState.CLOSED) {
                    main.post { close() }
                }
            }
        }) ?: return
        peer = pc
        val fail: (String) -> Unit = { err -> main.post { onStatus("WebRTC ошибка: $err") } }
        pc.setRemoteDescription(object : SdpAdapter(fail) {
            override fun onSetSuccess() {
                pc.createAnswer(object : SdpAdapter(fail) {
                    override fun onCreateSuccess(desc: SessionDescription) {
                        pc.setLocalDescription(object : SdpAdapter(fail) {
                            override fun onSetSuccess() = wait.localDescriptionSet()
                        }, desc)
                    }
                }, MediaConstraints())
            }
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    fun close() {
        closed = true
        gather?.cancel(); gather = null
        signal?.close(); signal = null
        videoTrack = null
        renderer?.let { r -> runCatching { r.release() } }; renderer = null
        output = null
        peer?.close(); peer?.dispose(); peer = null
        rtc?.dispose(); rtc = null
        opusIn.stop()
        audio.stop()
        onVideoView(null)
        onConnectedHost(null)
    }
}

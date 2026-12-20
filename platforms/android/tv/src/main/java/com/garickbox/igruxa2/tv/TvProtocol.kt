package com.garickbox.igruxa2.tv

import android.net.Uri
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class TvHostInfo(
    val name: String,
    val game: String,
    val address: String,
    val port: Int,
)

data class TvPairingTarget(
    val host: String,
    val port: Int,
    val game: String,
    val token: String,
)

object TvProtocol {
    const val VERSION = 1
    const val PORT = 38433
    const val SERVICE_TYPE = "_igruxa2._tcp"
    const val CHANNEL_AUDIO = "audio"
    const val SAMPLE_RATE = 48_000

    private const val URI_SCHEME = "igruxa2"
    private const val PACKET_AUDIO: Byte = 2
    private const val PACKET_BYE: Byte = 3
    private const val PACKET_AUDIO_OPUS: Byte = 5
    private const val AUDIO_HEADER_SIZE = 8
    private const val MAX_OPUS_FRAME = 1_276

    class OpusPacket(val seq: Int, val frame: ByteArray, val previous: ByteArray?)

    fun parsePairingUri(raw: String): TvPairingTarget? {
        val uri = runCatching { Uri.parse(raw.trim()) }.getOrNull() ?: return null
        if (uri.scheme != URI_SCHEME) return null
        val host = uri.getQueryParameter("host")?.takeIf { it.isNotBlank() } ?: return null
        val port = uri.getQueryParameter("port")?.toIntOrNull()?.takeIf { it in 1..65535 } ?: PORT
        return TvPairingTarget(
            host = host,
            port = port,
            game = uri.getQueryParameter("game").orEmpty(),
            token = uri.getQueryParameter("token").orEmpty(),
        )
    }

    fun isBye(data: ByteBuffer): Boolean {
        val buf = data.duplicate()
        return buf.remaining() >= 1 && buf.get() == PACKET_BYE
    }

    fun decodeAudio(data: ByteBuffer): ByteArray? {
        val buf = data.duplicate()
        if (buf.remaining() <= AUDIO_HEADER_SIZE || buf.get() != PACKET_AUDIO) return null
        buf.position(buf.position() - 1 + AUDIO_HEADER_SIZE)
        val pcm = ByteArray(buf.remaining() and 3.inv())
        buf.get(pcm)
        return pcm
    }

    fun decodeOpus(data: ByteBuffer): OpusPacket? {
        val buf = data.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        if (buf.remaining() <= AUDIO_HEADER_SIZE || buf.get() != PACKET_AUDIO_OPUS) return null
        buf.get()
        val length = buf.short.toInt() and 0xffff
        val seq = buf.int
        if (length == 0 || length > MAX_OPUS_FRAME || length > buf.remaining()) return null
        val frame = ByteArray(length).also { buf.get(it) }
        val rest = buf.remaining()
        val previous = if (rest in 1..MAX_OPUS_FRAME) ByteArray(rest).also { buf.get(it) } else null
        return OpusPacket(seq, frame, previous)
    }
}

enum class TvQualityPreset(val id: String, val label: String, val width: Int, val height: Int, val bitrateBps: Int) {
    P360("360p", "360p", 640, 360, 2_500_000),
    P480("480p", "480p", 854, 480, 4_000_000),
    P540("540p", "540p", 960, 540, 6_000_000),
    P720("720p", "720p", 1280, 720, 10_000_000),
    P900("900p", "900p", 1600, 900, 14_000_000),
    P1080("1080p", "1080p", 1920, 1080, 18_000_000),
    P1440("1440p", "2K", 2560, 1440, 28_000_000);

    companion object {
        fun fromId(id: String?): TvQualityPreset =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: P720
    }
}

enum class TvZoomMode(val id: String, val label: String) {
    FIT("fit", "Fit"),
    FILL("fill", "Весь экран"),
    ZOOM("zoom", "Зум 1.2×");

    fun next(): TvZoomMode = entries[(entries.indexOf(this) + 1) % entries.size]

    companion object {
        fun fromId(id: String?): TvZoomMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: FIT
    }
}

enum class TvBufferMode(val id: String, val label: String, val maxAudioMs: Int) {
    LOW_LATENCY("low_latency", "Мин. пинг", 80),
    SMOOTH("smooth", "Плавнее", 200);

    fun next(): TvBufferMode = if (this == LOW_LATENCY) SMOOTH else LOW_LATENCY

    companion object {
        fun fromId(id: String?): TvBufferMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: LOW_LATENCY
    }
}

enum class TvShaderMode(val id: String, val label: String, val glMode: Float) {
    OFF("off", "Выкл", 0f),
    CAS("cas", "CAS", 1f),
    PSEUDO_HDR("hdr", "HDR", 2f),
    BOOST("boost", "Буст", 3f),
    CRT("crt", "CRT", 4f);

    fun next(): TvShaderMode = entries[(entries.indexOf(this) + 1) % entries.size]

    companion object {
        fun fromId(id: String?): TvShaderMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: OFF
    }
}

enum class TvShaderStrength(val id: String, val label: String, val value: Float) {
    LOW("low", "Слабо", 0.35f),
    MED("med", "Средне", 0.65f),
    HIGH("high", "Сильно", 1.0f);

    fun next(): TvShaderStrength = entries[(entries.indexOf(this) + 1) % entries.size]

    companion object {
        fun fromId(id: String?): TvShaderStrength =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: MED
    }
}

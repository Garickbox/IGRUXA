package com.garickbox.igruxa2.remoteplay

import android.net.Uri
import java.security.SecureRandom

internal object TvProtocol {
    const val SERVICE_TYPE = "_igruxa2._tcp"
    const val URI_SCHEME = "igruxa2"
    const val URI_HOST = "tv"

    fun generateToken(): String {
        val bytes = ByteArray(12)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun buildPairingUri(host: String, port: Int, game: String, token: String): String {
        return Uri.Builder()
            .scheme(URI_SCHEME)
            .authority(URI_HOST)
            .appendQueryParameter("host", host)
            .appendQueryParameter("port", port.toString())
            .appendQueryParameter("game", game)
            .appendQueryParameter("token", token)
            .build()
            .toString()
    }

    data class PairingTarget(val host: String, val port: Int, val game: String, val token: String)

    fun parsePairingUri(raw: String): PairingTarget? {
        val uri = runCatching { Uri.parse(raw.trim()) }.getOrNull() ?: return null
        if (uri.scheme != URI_SCHEME) return null
        val host = uri.getQueryParameter("host")?.takeIf { it.isNotBlank() } ?: return null
        val port = uri.getQueryParameter("port")?.toIntOrNull()?.takeIf { it in 1..65535 } ?: RemotePlayProtocol.PORT
        val game = uri.getQueryParameter("game").orEmpty()
        val token = uri.getQueryParameter("token").orEmpty()
        return PairingTarget(host, port, game, token)
    }
}

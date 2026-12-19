package com.garickbox.igruxa2.catalog

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object CatalogSourcesStore {
    private const val PREFS = "igruxa_catalog_sources"
    private const val K_URLS = "custom_urls"
    private const val K_PING = "ping_cache"
    private const val K_HIDE_DEAD = "hide_dead"
    private const val TTL_MS = 24L * 60L * 60L * 1000L

    fun getCustomUrls(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(K_URLS, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val u = arr.optString(i).trim()
                if (u.startsWith("http://") || u.startsWith("https://")) add(u)
            }
        }.distinct()
    }

    fun addCustomUrl(context: Context, url: String): Boolean {
        val clean = url.trim()
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) return false
        val list = (getCustomUrls(context) + clean).distinct()
        saveUrls(context, list)
        return true
    }

    fun removeCustomUrl(context: Context, url: String) {
        saveUrls(context, getCustomUrls(context).filterNot { it == url })
    }

    private fun saveUrls(context: Context, list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(K_URLS, arr.toString()).apply()
    }

    fun isHideDead(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(K_HIDE_DEAD, false)

    fun setHideDead(context: Context, hide: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(K_HIDE_DEAD, hide).apply()
    }

    fun getCachedPing(context: Context, url: String): Boolean? {
        val obj = loadPingObj(context).optJSONObject(url) ?: return null
        val ts = obj.optLong("ts", 0L)
        if (System.currentTimeMillis() - ts > TTL_MS) return null
        return obj.optBoolean("ok", true)
    }

    fun pingUrl(context: Context, url: String): Boolean {
        getCachedPing(context, url)?.let { return it }
        val ok = runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "IGRUXA-Android/2.0")
            }
            try {
                val code = conn.responseCode
                if (code == 405) true else code in 200..399
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)
        val all = loadPingObj(context)
        all.put(url, JSONObject().put("ok", ok).put("ts", System.currentTimeMillis()))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(K_PING, all.toString()).apply()
        return ok
    }

    fun clearPingCache(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(K_PING).apply()
    }

    private fun loadPingObj(context: Context): JSONObject {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(K_PING, "{}") ?: "{}"
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }
}

package com.andreskury.ipgtv.data.sync

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Lightweight "does this stream answer like a stream" check. Mirrors pipeline/build.py. */
class StreamProber(base: OkHttpClient) {
    private val http = base.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    fun check(url: String, userAgent: String?, referrer: String?): Boolean = runCatching {
        val (ok, body, finalUrl) = fetch(url, userAgent, referrer, 65536) ?: return false
        if (!ok) return false
        val text = body.decodeToString()
        when {
            text.trimStart().startsWith("#EXTM3U") -> {
                if (!text.contains("#EXT-X-STREAM-INF")) return text.contains("#EXTINF") || text.contains("#EXT-X-TARGETDURATION")
                val lines = text.lines()
                val idx = lines.indexOfFirst { it.startsWith("#EXT-X-STREAM-INF") }
                val variant = lines.drop(idx + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim() ?: return false
                val vUrl = finalUrl.resolve(variant) ?: return false
                val (vOk, vBody, _) = fetch(vUrl.toString(), userAgent, referrer, 32768) ?: return false
                vOk && vBody.decodeToString().trimStart().startsWith("#EXTM3U")
            }
            text.contains("<MPD") -> true
            body.isNotEmpty() && body[0] == 0x47.toByte() -> true
            else -> false
        }
    }.getOrDefault(false)

    private fun fetch(url: String, ua: String?, ref: String?, limit: Long): Triple<Boolean, ByteArray, okhttp3.HttpUrl>? {
        val req = Request.Builder().url(url).header("User-Agent", ua ?: DEFAULT_UA).apply { if (ref != null) header("Referer", ref) }.build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return Triple(false, ByteArray(0), r.request.url)
            val src = r.body.source()
            src.request(limit)
            val n = minOf(limit, src.buffer.size)
            return Triple(true, src.buffer.readByteArray(n), r.request.url)
        }
    }

    companion object { const val DEFAULT_UA = "VLC/3.0.21 LibVLC/3.0.21" }
}

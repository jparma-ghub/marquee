package com.janparma.marquee.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** One shared HTTP client with a 50 MB disk cache, so catalogs and posters come back instantly. */
object Net {
    lateinit var client: OkHttpClient
        private set
    private val JSON = "application/json".toMediaType()

    fun init(ctx: Context) {
        if (::client.isInitialized) return
        client = OkHttpClient.Builder()
            .cache(Cache(File(ctx.cacheDir, "http"), 50L * 1024 * 1024))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    class HttpError(val code: Int, msg: String) : IOException(msg)

    suspend fun text(
        url: String,
        method: String = "GET",
        body: String? = null,
        headers: Map<String, String> = emptyMap()
    ): String = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(url).header("User-Agent", "Marquee/0.2 (Android TV)")
        headers.forEach { (k, v) -> b.header(k, v) }
        when (method) {
            "GET" -> b.get()
            "DELETE" -> if (body != null) b.delete(body.toRequestBody(JSON)) else b.delete()
            else -> b.method(method, (body ?: "").toRequestBody(JSON))
        }
        client.newCall(b.build()).execute().use { r ->
            val t = r.body?.string() ?: ""
            if (!r.isSuccessful) throw HttpError(r.code, "HTTP ${r.code}: ${t.take(200)}")
            t
        }
    }

    suspend fun obj(url: String, method: String = "GET", body: String? = null, headers: Map<String, String> = emptyMap()): JSONObject =
        JSONObject(text(url, method, body, headers).ifBlank { "{}" })

    suspend fun arr(url: String, method: String = "GET", body: String? = null, headers: Map<String, String> = emptyMap()): JSONArray =
        JSONArray(text(url, method, body, headers).ifBlank { "[]" })
}

fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONArray.strings(): List<String> = (0 until length()).map { optString(it) }
fun JSONObject.str(k: String): String = if (isNull(k)) "" else optString(k, "")

package com.janparma.marquee.data

import android.content.Context
import android.content.SharedPreferences
import com.janparma.marquee.Config
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Talks to your Supabase project: email sign-in, the database (REST) and live updates
 * (Realtime), so changes made on the website reach the TV within seconds.
 */
object Supa {
    private val base = Config.SUPABASE_URL.trimEnd('/')
    private val key = Config.SUPABASE_ANON_KEY
    private lateinit var prefs: SharedPreferences
    private val refreshLock = Mutex()

    var userId: String? = null; private set
    var email: String? = null; private set
    private var access: String? = null
    private var refresh: String? = null
    private var expiresAt: Long = 0

    val configured: Boolean get() = !base.contains("PASTE") && !key.contains("PASTE")
    val signedIn: Boolean get() = refresh != null

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("supa", Context.MODE_PRIVATE)
        access = prefs.getString("access", null)
        refresh = prefs.getString("refresh", null)
        userId = prefs.getString("uid", null)
        email = prefs.getString("email", null)
        expiresAt = prefs.getLong("exp", 0)
    }

    private fun save(o: JSONObject) {
        access = o.str("access_token"); refresh = o.str("refresh_token")
        expiresAt = System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000 - 60_000
        o.optJSONObject("user")?.let { userId = it.str("id"); email = it.str("email") }
        prefs.edit().putString("access", access).putString("refresh", refresh).putString("uid", userId)
            .putString("email", email).putLong("exp", expiresAt).apply()
    }

    private val anonHeaders get() = mapOf("apikey" to key, "Content-Type" to "application/json")

    suspend fun signIn(email: String, password: String) {
        val body = JSONObject().put("email", email.trim()).put("password", password).toString()
        save(Net.obj("$base/auth/v1/token?grant_type=password", "POST", body, anonHeaders))
    }

    suspend fun signUp(email: String, password: String) {
        val body = JSONObject().put("email", email.trim()).put("password", password).toString()
        val r = Net.obj("$base/auth/v1/signup", "POST", body, anonHeaders)
        if (r.has("access_token")) save(r) else throw IllegalStateException("Check your email to confirm the account, then sign in.")
    }

    fun signOut() {
        access = null; refresh = null; userId = null; email = null
        prefs.edit().clear().apply()
        Live.stop()
    }

    suspend fun token(): String = refreshLock.withLock {
        if (access == null || System.currentTimeMillis() > expiresAt) {
            val r = refresh ?: throw IllegalStateException("Not signed in")
            save(Net.obj("$base/auth/v1/token?grant_type=refresh_token", "POST", JSONObject().put("refresh_token", r).toString(), anonHeaders))
        }
        access!!
    }

    private suspend fun authHeaders(extra: Map<String, String> = emptyMap()) =
        anonHeaders + mapOf("Authorization" to "Bearer ${token()}") + extra

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")

    /** GET /rest/v1/{table}?{query} */
    suspend fun select(table: String, query: String): List<JSONObject> =
        Net.arr("$base/rest/v1/$table?$query", headers = authHeaders()).objects()

    suspend fun insert(table: String, rows: JSONArray): List<JSONObject> =
        Net.arr("$base/rest/v1/$table", "POST", rows.toString(), authHeaders(mapOf("Prefer" to "return=representation"))).objects()

    suspend fun upsert(table: String, rows: JSONArray, onConflict: String) {
        Net.text("$base/rest/v1/$table?on_conflict=${enc(onConflict)}", "POST", rows.toString(),
            authHeaders(mapOf("Prefer" to "resolution=merge-duplicates,return=minimal")))
    }

    suspend fun update(table: String, filter: String, patch: JSONObject) {
        Net.text("$base/rest/v1/$table?$filter", "PATCH", patch.toString(), authHeaders(mapOf("Prefer" to "return=minimal")))
    }

    suspend fun delete(table: String, filter: String) {
        Net.text("$base/rest/v1/$table?$filter", "DELETE", null, authHeaders())
    }

    fun eq(v: String) = "eq.${enc(v)}"

    /** Live updates over Supabase Realtime (Phoenix channel protocol). */
    object Live {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private var ws: WebSocket? = null
        private var loop: Job? = null
        private var ref = 1
        var onChange: (table: String) -> Unit = {}

        fun start() {
            if (loop?.isActive == true || !configured) return
            loop = scope.launch {
                while (isActive) {
                    try {
                        val tok = token()
                        val url = base.replaceFirst("http", "ws") + "/realtime/v1/websocket?apikey=${enc(key)}&vsn=1.0.0"
                        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
                        ws = Net.client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                            override fun onOpen(webSocket: WebSocket, response: Response) {
                                val changes = JSONArray()
                                listOf("home_rows", "addons", "profiles", "settings").forEach {
                                    changes.put(JSONObject().put("event", "*").put("schema", "public").put("table", it))
                                }
                                val join = JSONObject().put("topic", "realtime:marquee").put("event", "phx_join").put("ref", "${ref++}").put("join_ref", "1")
                                    .put("payload", JSONObject().put("access_token", tok).put("config", JSONObject()
                                        .put("broadcast", JSONObject().put("self", false))
                                        .put("presence", JSONObject().put("key", ""))
                                        .put("postgres_changes", changes)))
                                webSocket.send(join.toString())
                            }
                            override fun onMessage(webSocket: WebSocket, text: String) {
                                val m = try { JSONObject(text) } catch (e: Exception) { return }
                                if (m.str("event") == "postgres_changes") {
                                    val table = m.optJSONObject("payload")?.optJSONObject("data")?.str("table") ?: return
                                    onChange(table)
                                }
                            }
                            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { done.complete(Unit) }
                            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { done.complete(Unit) }
                        })
                        val beat = launch {
                            while (isActive) {
                                delay(25_000)
                                ws?.send(JSONObject().put("topic", "phoenix").put("event", "heartbeat").put("payload", JSONObject()).put("ref", "${ref++}").toString())
                            }
                        }
                        // Reconnect every 50 minutes with a fresh token, or straight away if the socket drops.
                        kotlinx.coroutines.withTimeoutOrNull(50 * 60_000L) { done.await() }
                        beat.cancel()
                        ws?.close(1000, null)
                    } catch (e: Exception) { /* offline: try again shortly */ }
                    delay(4000)
                }
            }
        }

        fun stop() { loop?.cancel(); loop = null; ws?.close(1000, null); ws = null }
    }
}

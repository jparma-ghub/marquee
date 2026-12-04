package com.nuvio.tv.core.marquee

import android.content.Context
import android.util.Base64
import android.util.Log
import com.nuvio.tv.data.local.LibraryPreferences
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.SavedLibraryItem
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.LibraryRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.Deflater
import java.util.zip.Inflater
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Marquee fork: two-way sync with a Stremio account.
 *
 * Pull: add-ons, library, Continue watching positions and watched history come in from Stremio.
 * Push: what you add to or remove from the library, and what you watch here, is written back
 * to Stremio's library (the same libraryItem records the Stremio apps use).
 */
@Singleton
class StremioSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val addonRepository: AddonRepository,
    private val libraryPreferences: LibraryPreferences,
    private val libraryRepository: LibraryRepository,
    private val watchProgressRepository: WatchProgressRepository,
) {
    data class Status(
        val email: String? = null,
        val busy: Boolean = false,
        val message: String? = null,
        val lastSync: Long = 0L,
    )

    private val prefs = context.getSharedPreferences("marquee_stremio", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private val mutex = Mutex()

    private val _status = MutableStateFlow(
        Status(email = prefs.getString(KEY_EMAIL, null), lastSync = prefs.getLong(KEY_LAST_SYNC, 0L))
    )
    val status: StateFlow<Status> = _status

    /** Stremio libraryItem records by id, as last seen on the server. */
    private val remote = ConcurrentHashMap<String, JSONObject>()
    /** Signature of each progress row already in step with Stremio, so nothing echoes back. */
    private val synced = ConcurrentHashMap<String, String>()
    /** Cinemeta video id order per series, used for Stremio's watched bitfield. */
    private val videoOrder = ConcurrentHashMap<String, List<String>>()
    @Volatile private var lastLibraryIds: Set<String>? = null
    private var observers: Job? = null
    private var started = false

    private val authKey: String? get() = prefs.getString(KEY_AUTH, null)
    val isSignedIn: Boolean get() = authKey != null

    fun start() {
        if (started) return
        started = true
        scope.launch {
            if (isSignedIn) runCatching { pullAll() }.onFailure { report(it) }
            startObservers()
            while (true) {
                delay(PULL_EVERY_MS)
                if (isSignedIn) runCatching { pullAll() }.onFailure { report(it) }
            }
        }
    }

    suspend fun signIn(email: String, password: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            _status.value = _status.value.copy(busy = true, message = "Signing in…")
            val res = call(
                "login",
                JSONObject()
                    .put("type", "Login")
                    .put("email", email.trim())
                    .put("password", password)
                    .put("facebook", false)
            )
            val key = res.optString("authKey").takeIf { it.isNotBlank() }
                ?: throw IOException("Stremio didn't return a session")
            prefs.edit()
                .putString(KEY_AUTH, key)
                .putString(KEY_EMAIL, res.optJSONObject("user")?.optString("email") ?: email.trim())
                .putLong(KEY_PUSH_CURSOR, System.currentTimeMillis())
                .apply()
            _status.value = Status(email = prefs.getString(KEY_EMAIL, null))
            pullAll()
        }.onFailure { report(it) }
    }

    fun signOut() {
        prefs.edit().clear().apply()
        remote.clear(); synced.clear(); lastLibraryIds = null
        _status.value = Status(message = "Signed out of Stremio")
    }

    fun syncNow() {
        scope.launch { runCatching { pullAll() }.onFailure { report(it) } }
    }

    // ---------------------------------------------------------------- pull

    private suspend fun pullAll() = mutex.withLock {
        val key = authKey ?: return@withLock
        _status.value = _status.value.copy(busy = true, message = "Syncing with Stremio…")

        val added = pullAddons(key)
        val lib = pullLibrary(key)

        val now = System.currentTimeMillis()
        prefs.edit().putLong(KEY_LAST_SYNC, now).apply()
        _status.value = _status.value.copy(
            busy = false,
            lastSync = now,
            message = buildString {
                append("Synced")
                if (added > 0) append(" · $added new add-on" + if (added == 1) "" else "s")
                append(" · ${lib.first} in library · ${lib.second} in progress")
            }
        )
    }

    private suspend fun pullAddons(key: String): Int {
        val res = call("addonCollectionGet", JSONObject().put("authKey", key).put("update", true))
        val list = res.optJSONArray("addons") ?: return 0
        val installed = addonRepository.getInstalledAddons().first().map { norm(it.baseUrl) }.toSet()
        var added = 0
        for (i in 0 until list.length()) {
            val url = list.optJSONObject(i)?.optString("transportUrl").orEmpty()
            if (url.isBlank() || isBuiltIn(url)) continue
            if (norm(url) in installed) continue
            runCatching { addonRepository.addAddon(url) }
                .onSuccess { added++ }
                .onFailure { Log.w(TAG, "add-on $url", it) }
        }
        return added
    }

    /** Returns (library count, in-progress count). */
    private suspend fun pullLibrary(key: String): Pair<Int, Int> {
        val res = call(
            "datastoreGet",
            JSONObject().put("authKey", key).put("collection", "libraryItem")
                .put("ids", JSONArray()).put("all", true)
        )
        val items = res.optJSONArray("result") ?: JSONArray()
        val knownInLibrary = prefs.getStringSet(KEY_LIB_IDS, emptySet())!!.toMutableSet()

        val localLibrary = libraryPreferences.getAllItems().map { it.id }.toMutableSet()
        val localProgress = watchProgressRepository.allProgress.first()
            .associateBy { progressKey(it.contentId, it.videoId) }

        // Version 2 rewrites watched rows imported by version 1, which got today's date
        // instead of the date they were watched in Stremio (that scrambled Continue watching).
        val rewrite = prefs.getInt(KEY_IMPORT_VERSION, 0) < IMPORT_VERSION
        val toSave = mutableListOf<WatchProgress>()
        val toComplete = mutableListOf<WatchProgress>()
        var inLibrary = 0

        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val id = item.optString("_id")
            if (id.isBlank()) continue
            val type = item.optString("type")
            if (type != "movie" && type != "series") continue
            remote[id] = item

            val removed = item.optBoolean("removed") || item.optBoolean("temp")
            if (!removed) {
                inLibrary++
                if (id !in localLibrary) {
                    libraryPreferences.addItem(
                        SavedLibraryItem(
                            id = id,
                            type = type,
                            name = item.optString("name"),
                            poster = item.optString("poster").ifBlank { null },
                            posterShape = PosterShape.POSTER,
                            background = item.optString("background").ifBlank { null },
                            description = null,
                            releaseInfo = item.optString("year").ifBlank { null },
                            imdbRating = null,
                            genres = emptyList(),
                            addonBaseUrl = null,
                            addedAt = parseTime(item.optString("_ctime"))
                        )
                    )
                    localLibrary += id
                }
                knownInLibrary += id
            } else if (id in knownInLibrary) {
                // Removed in Stremio since the last sync.
                if (id in localLibrary) libraryPreferences.removeItem(id, type)
                knownInLibrary -= id
            }

            val st = item.optJSONObject("state") ?: continue
            val lastWatched = parseTime(st.optString("lastWatched"))

            // Continue watching position
            val offset = st.optLong("timeOffset")
            val duration = st.optLong("duration")
            if (offset > 0 && duration > 0) {
                val videoId = st.optString("video_id").ifBlank { id }
                val (season, episode) = seasonEpisode(videoId)
                val p = WatchProgress(
                    contentId = id,
                    contentType = type,
                    name = item.optString("name"),
                    poster = item.optString("poster").ifBlank { null },
                    backdrop = item.optString("background").ifBlank { null },
                    logo = null,
                    videoId = videoId,
                    season = season,
                    episode = episode,
                    episodeTitle = null,
                    position = offset,
                    duration = duration,
                    lastWatched = lastWatched,
                )
                val pk = progressKey(id, videoId)
                val local = localProgress[pk]
                if (local == null || local.lastWatched < lastWatched) toSave += p
                synced[pk] = signature(p)
            }

            // Watched movies
            if (type == "movie" && (st.optInt("timesWatched") > 0 || st.optInt("flaggedWatched") > 0)) {
                val local = localProgress[progressKey(id, id)]
                if (rewrite || local == null || !local.isCompleted()) {
                    toComplete += completedRow(id, type, item, id, null, null, lastWatched)
                }
            }

            // Watched episodes (Stremio keeps them as a compressed bitfield)
            val watched = st.optString("watched")
            if (type == "series" && watched.isNotBlank() && (rewrite || prefs.getString("w_$id", null) != watched)) {
                val order = videoIds(id)
                if (order.isNotEmpty()) {
                    val done = decodeWatched(watched, order)
                    val localEp = watchProgressRepository.getAllEpisodeProgress(id).first()
                    for (vid in done) {
                        val (s, e) = seasonEpisode(vid)
                        if (s == null || e == null) continue
                        if (!rewrite && localEp[s to e]?.isCompleted() == true) continue
                        toComplete += completedRow(id, type, item, vid, s, e, lastWatched)
                    }
                    prefs.edit().putString("w_$id", watched).apply()
                }
            }
        }

        if (toSave.isNotEmpty()) watchProgressRepository.saveProgressBatch(toSave, syncRemote = false)
        if (toComplete.isNotEmpty()) {
            // Saved directly (not markAsCompleted) so each row keeps the date it was watched in Stremio.
            watchProgressRepository.saveProgressBatch(toComplete, syncRemote = false)
            toComplete.forEach { synced[progressKey(it.contentId, it.videoId)] = "done" }
        }
        prefs.edit().putStringSet(KEY_LIB_IDS, knownInLibrary).putInt(KEY_IMPORT_VERSION, IMPORT_VERSION).apply()
        lastLibraryIds = libraryPreferences.getAllItems().map { it.id }.toSet()

        val inProgress = items.let { arr ->
            (0 until arr.length()).count { arr.optJSONObject(it)?.optJSONObject("state")?.optLong("timeOffset", 0L) ?: 0L > 0L }
        }
        return inLibrary to inProgress
    }

    private fun completedRow(
        id: String, type: String, item: JSONObject, videoId: String, season: Int?, episode: Int?, at: Long
    ) = WatchProgress(
        contentId = id,
        contentType = type,
        name = item.optString("name"),
        poster = item.optString("poster").ifBlank { null },
        backdrop = item.optString("background").ifBlank { null },
        logo = null,
        videoId = videoId,
        season = season,
        episode = episode,
        episodeTitle = null,
        position = 1L,
        duration = 1L,
        lastWatched = at,
    )

    // ---------------------------------------------------------------- push

    @OptIn(FlowPreview::class)
    private fun startObservers() {
        observers?.cancel()
        observers = scope.launch {
            launch {
                watchProgressRepository.allProgress
                    .debounce(8_000)
                    .collect { list -> if (isSignedIn) runCatching { pushProgress(list) }.onFailure { report(it) } }
            }
            launch {
                libraryRepository.libraryItems
                    .map { items -> items.map { it.id to it }.toMap() }
                    .distinctUntilChanged()
                    .debounce(2_000)
                    .collect { byId -> if (isSignedIn) runCatching { pushLibrary(byId) }.onFailure { report(it) } }
            }
        }
    }

    private suspend fun pushProgress(list: List<WatchProgress>) = mutex.withLock {
        val key = authKey ?: return@withLock
        val cursor = prefs.getLong(KEY_PUSH_CURSOR, System.currentTimeMillis())
        val changes = JSONArray()
        var newest = cursor
        // Only the latest row per title matters to Stremio (one libraryItem per title).
        val latestPerTitle = list
            .filter { it.lastWatched > cursor && it.source == WatchProgress.SOURCE_LOCAL }
            .groupBy { it.contentId }
            .mapValues { (_, rows) -> rows.maxBy { it.lastWatched } }
        for ((_, p) in latestPerTitle) {
            val pk = progressKey(p.contentId, p.videoId)
            val sig = if (p.isCompleted()) "done" else signature(p)
            if (synced[pk] == sig) continue
            val type = if (p.contentType.equals("movie", true)) "movie" else "series"
            val item = remote[p.contentId]?.let { JSONObject(it.toString()) }
                ?: newItem(p.contentId, type, p.name, p.poster, inLibrary = false)
            val st = item.optJSONObject("state") ?: JSONObject().also { item.put("state", it) }
            st.put("lastWatched", iso(p.lastWatched))
            st.put("video_id", p.videoId)
            st.put("duration", p.duration.coerceAtLeast(0))
            p.season?.let { st.put("season", it) }
            p.episode?.let { st.put("episode", it) }
            if (p.isCompleted()) {
                st.put("timeOffset", 0)
                if (type == "movie") {
                    st.put("timesWatched", st.optInt("timesWatched") + 1)
                    st.put("flaggedWatched", 1)
                } else {
                    val order = videoIds(p.contentId)
                    if (order.isNotEmpty()) {
                        val done = decodeWatched(st.optString("watched"), order).toMutableSet()
                        done += p.videoId
                        val encoded = encodeWatched(done, order)
                        st.put("watched", encoded)
                        prefs.edit().putString("w_${p.contentId}", encoded).apply()
                    }
                }
            } else {
                st.put("timeOffset", p.position.coerceAtLeast(0))
            }
            item.put("_mtime", iso(System.currentTimeMillis()))
            changes.put(item)
            remote[p.contentId] = item
            synced[pk] = sig
            if (p.lastWatched > newest) newest = p.lastWatched
        }
        if (changes.length() == 0) return@withLock
        call("datastorePut", JSONObject().put("authKey", key).put("collection", "libraryItem").put("changes", changes))
        prefs.edit().putLong(KEY_PUSH_CURSOR, newest).apply()
    }

    private suspend fun pushLibrary(byId: Map<String, com.nuvio.tv.domain.model.LibraryEntry>) = mutex.withLock {
        val key = authKey ?: return@withLock
        val now = byId.keys
        val before = lastLibraryIds
        lastLibraryIds = now
        if (before == null) return@withLock // first look: just remember what's there
        val changes = JSONArray()
        val known = prefs.getStringSet(KEY_LIB_IDS, emptySet())!!.toMutableSet()
        for (id in now - before) {
            val e = byId.getValue(id)
            val type = if (e.type.equals("movie", true)) "movie" else "series"
            val item = remote[id]?.let { JSONObject(it.toString()) }
                ?: newItem(id, type, e.name, e.poster, inLibrary = true)
            if (!item.optBoolean("removed") && !item.optBoolean("temp") && remote.containsKey(id)) { known += id; continue }
            item.put("removed", false).put("temp", false).put("_mtime", iso(System.currentTimeMillis()))
            changes.put(item); remote[id] = item; known += id
        }
        for (id in before - now) {
            val item = remote[id]?.let { JSONObject(it.toString()) } ?: continue
            if (item.optBoolean("removed")) { known -= id; continue }
            item.put("removed", true).put("_mtime", iso(System.currentTimeMillis()))
            changes.put(item); remote[id] = item; known -= id
        }
        prefs.edit().putStringSet(KEY_LIB_IDS, known).apply()
        if (changes.length() == 0) return@withLock
        call("datastorePut", JSONObject().put("authKey", key).put("collection", "libraryItem").put("changes", changes))
    }

    private fun newItem(id: String, type: String, name: String, poster: String?, inLibrary: Boolean): JSONObject {
        val now = iso(System.currentTimeMillis())
        return JSONObject()
            .put("_id", id)
            .put("name", name)
            .put("type", type)
            .put("poster", poster ?: JSONObject.NULL)
            .put("posterShape", "poster")
            .put("removed", !inLibrary)
            .put("temp", !inLibrary)
            .put("_ctime", now)
            .put("_mtime", now)
            .put(
                "state", JSONObject()
                    .put("lastWatched", now)
                    .put("timeWatched", 0)
                    .put("timeOffset", 0)
                    .put("overallTimeWatched", 0)
                    .put("timesWatched", 0)
                    .put("flaggedWatched", 0)
                    .put("duration", 0)
                    .put("video_id", JSONObject.NULL)
                    .put("watched", JSONObject.NULL)
                    .put("noNotif", false)
            )
            .put(
                "behaviorHints", JSONObject()
                    .put("defaultVideoId", JSONObject.NULL)
                    .put("featuredVideoId", JSONObject.NULL)
                    .put("hasScheduledVideos", false)
            )
    }

    // ---------------------------------------------------------------- helpers

    private fun call(method: String, body: JSONObject): JSONObject {
        val req = Request.Builder()
            .url("https://api.strem.io/api/$method")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            val json = runCatching { JSONObject(text) }.getOrElse { throw IOException("Stremio error ${r.code}") }
            json.optJSONObject("error")?.let { err ->
                if (err.optInt("code") == 1 || err.optString("message").contains("session", true)) {
                    prefs.edit().remove(KEY_AUTH).apply()
                    throw IOException("Stremio session expired, sign in again")
                }
                throw IOException(err.optString("message", "Stremio error"))
            }
            return when (val result = json.opt("result")) {
                is JSONObject -> result
                is JSONArray -> JSONObject().put("result", result)
                else -> JSONObject()
            }
        }
    }

    private fun videoIds(seriesId: String): List<String> {
        videoOrder[seriesId]?.let { return it }
        if (!seriesId.startsWith("tt")) return emptyList()
        return runCatching {
            val req = Request.Builder().url("https://v3-cinemeta.strem.io/meta/series/$seriesId.json").build()
            http.newCall(req).execute().use { r ->
                val videos = JSONObject(r.body?.string().orEmpty()).optJSONObject("meta")?.optJSONArray("videos")
                    ?: JSONArray()
                (0 until videos.length()).mapNotNull { videos.optJSONObject(it)?.optString("id")?.ifBlank { null } }
            }
        }.getOrDefault(emptyList()).also { if (it.isNotEmpty()) videoOrder[seriesId] = it }
    }

    private fun report(t: Throwable) {
        Log.w(TAG, "Stremio sync", t)
        _status.value = _status.value.copy(
            busy = false,
            email = prefs.getString(KEY_EMAIL, null).takeIf { isSignedIn },
            message = t.message ?: "Stremio sync failed"
        )
    }

    companion object {
        private const val TAG = "MarqueeStremio"
        private const val KEY_AUTH = "authKey"
        private const val KEY_EMAIL = "email"
        private const val KEY_LAST_SYNC = "lastSync"
        private const val KEY_PUSH_CURSOR = "pushCursor"
        private const val KEY_LIB_IDS = "libraryIds"
        private const val KEY_IMPORT_VERSION = "importVersion"
        private const val IMPORT_VERSION = 2
        private const val PULL_EVERY_MS = 20 * 60 * 1000L

        private val BUILT_IN = listOf(
            "v3-cinemeta.strem.io", "cinemeta.strem.io", "watchhub.strem.io", "opensubtitles.strem.io",
            "opensubtitles-v3.strem.io", "channels.strem.io", "caching.stremio.net/publicdomainmovies",
            "127.0.0.1", "localhost"
        )

        fun isBuiltIn(url: String) = BUILT_IN.any { url.contains(it, ignoreCase = true) }

        fun norm(url: String) = url.trim().removeSuffix("/").removeSuffix("/manifest.json")
            .removePrefix("https://").removePrefix("http://").lowercase()

        fun progressKey(contentId: String, videoId: String) = "$contentId|$videoId"

        fun signature(p: WatchProgress) = "${p.videoId}|${p.position / 30_000}"

        fun seasonEpisode(videoId: String): Pair<Int?, Int?> {
            val parts = videoId.split(":")
            if (parts.size < 3) return null to null
            return parts[parts.size - 2].toIntOrNull() to parts[parts.size - 1].toIntOrNull()
        }

        private fun fmt(pattern: String) = SimpleDateFormat(pattern, Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        fun iso(ms: Long): String = fmt("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").format(Date(ms))

        fun parseTime(s: String?): Long {
            if (s.isNullOrBlank()) return 0L
            for (p in listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")) {
                runCatching { return fmt(p).parse(s)!!.time }
            }
            return 0L
        }

        /** "anchorVideoId:anchorLength:base64(zlib(bits))" -> watched video ids. */
        fun decodeWatched(watched: String?, order: List<String>): Set<String> {
            if (watched.isNullOrBlank() || order.isEmpty()) return emptySet()
            val parts = watched.split(":")
            if (parts.size < 3) return emptySet()
            val b64 = parts.last()
            val anchorLength = parts[parts.size - 2].toIntOrNull() ?: return emptySet()
            val anchor = parts.dropLast(2).joinToString(":")
            val bytes = runCatching { inflate(Base64.decode(b64, Base64.DEFAULT)) }.getOrNull() ?: return emptySet()
            val anchorIndex = order.indexOf(anchor)
            if (anchorIndex < 0) return emptySet()
            val offset = (anchorLength - 1) - anchorIndex
            val out = mutableSetOf<String>()
            order.forEachIndexed { i, id ->
                val bit = i + offset
                if (bit >= 0 && bit / 8 < bytes.size && (bytes[bit / 8].toInt() shr (bit % 8)) and 1 == 1) out += id
            }
            return out
        }

        fun encodeWatched(done: Set<String>, order: List<String>): String {
            val bytes = ByteArray((order.size + 7) / 8)
            order.forEachIndexed { i, id ->
                if (id in done) bytes[i / 8] = (bytes[i / 8].toInt() or (1 shl (i % 8))).toByte()
            }
            return "${order.last()}:${order.size}:" + Base64.encodeToString(deflate(bytes), Base64.NO_WRAP)
        }

        private fun inflate(data: ByteArray): ByteArray {
            val inf = Inflater()
            inf.setInput(data)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                out.write(buf, 0, n)
            }
            inf.end()
            return out.toByteArray()
        }

        private fun deflate(data: ByteArray): ByteArray {
            val def = Deflater()
            def.setInput(data)
            def.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (!def.finished()) out.write(buf, 0, def.deflate(buf))
            def.end()
            return out.toByteArray()
        }
    }
}

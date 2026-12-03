package com.janparma.marquee.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

/** The open add-on protocol Stremio uses: catalogs, details, streams, subtitles. */
object Addons {
    fun supports(a: Addon, resource: String, type: String, id: String?): Boolean {
        val m = a.manifest
        val res = m.optJSONArray("resources") ?: return false
        for (i in 0 until res.length()) {
            val r = res.get(i)
            val name = if (r is JSONObject) r.str("name") else r.toString()
            if (name != resource) continue
            val types = ((r as? JSONObject)?.optJSONArray("types") ?: m.optJSONArray("types"))?.strings() ?: emptyList()
            val pre = ((r as? JSONObject)?.optJSONArray("idPrefixes") ?: m.optJSONArray("idPrefixes"))?.strings()
            if (types.contains(type) && (pre == null || id == null || pre.any { id.startsWith(it) })) return true
        }
        return false
    }

    fun metaToItem(o: JSONObject, fallbackType: String) = Item(
        id = o.str("id"), type = o.str("type").ifEmpty { fallbackType }, name = o.str("name"),
        poster = o.str("poster"), background = o.str("background")
    )

    suspend fun catalog(a: Addon, type: String, id: String, extra: String = ""): List<Item> {
        val path = if (extra.isEmpty()) "/catalog/$type/${enc(id)}.json" else "/catalog/$type/${enc(id)}/$extra.json"
        return Net.obj(a.base + path).optJSONArray("metas")?.objects()?.map { metaToItem(it, type) } ?: emptyList()
    }

    suspend fun meta(addons: List<Addon>, type: String, id: String): Meta {
        val fallback = Addon("https://v3-cinemeta.strem.io/manifest.json", JSONObject().put("resources", JSONArray().put("meta")).put("types", JSONArray().put("movie").put("series")).put("idPrefixes", JSONArray().put("tt")))
        val list = addons.filter { supports(it, "meta", type, id) }.ifEmpty { listOf(fallback) }
        for (a in list) {
            try {
                val m = Net.obj("${a.base}/meta/$type/${enc(id)}.json").optJSONObject("meta") ?: continue
                val videos = m.optJSONArray("videos")?.objects()?.map {
                    Video(it.str("id"), it.optInt("season"), it.optInt("episode", it.optInt("number")),
                        it.str("title").ifEmpty { it.str("name") }, it.str("overview").ifEmpty { it.str("description") },
                        it.str("thumbnail"), it.str("released"))
                }?.sortedWith(compareBy({ if (it.season == 0) 999 else it.season }, { it.episode })) ?: emptyList()
                return Meta(
                    id = m.str("id").ifEmpty { id }, type = m.str("type").ifEmpty { type }, name = m.str("name"),
                    poster = m.str("poster"), background = m.str("background"), logo = m.str("logo"),
                    description = m.str("description"), year = m.str("releaseInfo").ifEmpty { m.str("year") },
                    runtime = m.str("runtime"), genres = (m.optJSONArray("genres") ?: m.optJSONArray("genre"))?.strings() ?: emptyList(),
                    rating = m.str("imdbRating"), videos = videos
                )
            } catch (e: Exception) { }
        }
        throw IllegalStateException("None of your add-ons could describe this title")
    }

    /** Asks every stream add-on in parallel; each one gets 15 seconds. */
    suspend fun streams(addons: List<Addon>, type: String, videoId: String, onPartial: (List<Stream>) -> Unit): List<Stream> = coroutineScope {
        val all = java.util.Collections.synchronizedList(mutableListOf<Stream>())
        addons.filter { supports(it, "stream", type, videoId) }.map { a ->
            async {
                val got = withTimeoutOrNull(15_000) {
                    try { Net.obj("${a.base}/stream/$type/${enc(videoId)}.json").optJSONArray("streams")?.objects() } catch (e: Exception) { null }
                } ?: emptyList()
                all.addAll(got.map { s ->
                    val bh = s.optJSONObject("behaviorHints")
                    Stream(a.name, s.str("name").ifEmpty { a.name }, s.str("title").ifEmpty { s.str("description") }, s.str("url"),
                        s.str("infoHash"), s.str("externalUrl"), bh?.str("filename") ?: "", bh?.str("bingeGroup") ?: "",
                        bh?.optJSONObject("proxyHeaders")?.optJSONObject("request"))
                })
                onPartial(all.toList())
            }
        }.awaitAll()
        all.toList()
    }

    suspend fun subtitles(addons: List<Addon>, type: String, videoId: String, lang: String): JSONArray = coroutineScope {
        val lists = addons.filter { supports(it, "subtitles", type, videoId) }.map { a ->
            async { withTimeoutOrNull(8000) { try { Net.obj("${a.base}/subtitles/$type/${enc(videoId)}.json").optJSONArray("subtitles")?.objects() } catch (e: Exception) { null } } ?: emptyList() }
        }.awaitAll().flatten()
        JSONArray(lists.sortedByDescending { it.str("lang") == lang }.take(40))
    }

    suspend fun search(addons: List<Addon>, query: String): List<Pair<String, List<Item>>> = coroutineScope {
        val jobs = mutableListOf<kotlinx.coroutines.Deferred<Pair<String, List<Item>>?>>()
        for (a in addons) for (c in a.manifest.optJSONArray("catalogs")?.objects() ?: emptyList()) {
            val ok = c.optJSONArray("extra")?.objects()?.any { it.str("name") == "search" } == true ||
                c.optJSONArray("extraSupported")?.strings()?.contains("search") == true
            if (!ok) continue
            val type = c.str("type")
            jobs += async {
                withTimeoutOrNull(10_000) {
                    try {
                        val items = catalog(a, type, c.str("id"), "search=${enc(query)}")
                        if (items.isEmpty()) null else "${if (type == "series") "Shows" else "Movies"} · ${a.name}" to items
                    } catch (e: Exception) { null }
                }
            }
        }
        jobs.awaitAll().filterNotNull()
    }
}

/** TMDB: streaming-service rows, trending, curated lists. */
object Tmdb {
    private const val API = "https://api.themoviedb.org/3"
    private fun img(p: String, size: String) = if (p.isEmpty()) "" else "https://image.tmdb.org/t/p/$size$p"

    private fun toItem(o: JSONObject, mt: String): Item {
        val media = o.str("media_type").ifEmpty { mt }
        return Item(id = "tmdb:$media:${o.optInt("id")}", type = if (media == "tv") "series" else "movie",
            name = o.str("name").ifEmpty { o.str("title") }, poster = img(o.str("poster_path"), "w342"),
            background = img(o.str("backdrop_path"), "w1280"), tmdbId = o.optInt("id"))
    }

    suspend fun trending(key: String) = Net.obj("$API/trending/all/week?api_key=${enc(key)}")
        .optJSONArray("results")?.objects()?.filter { it.str("media_type") != "person" }?.map { toItem(it, "movie") } ?: emptyList()

    suspend fun provider(key: String, provider: Int, media: String) =
        Net.obj("$API/discover/$media?api_key=${enc(key)}&with_watch_providers=$provider&watch_region=CA&sort_by=popularity.desc")
            .optJSONArray("results")?.objects()?.map { toItem(it, media) } ?: emptyList()

    suspend fun list(key: String, listId: String) = Net.obj("$API/list/${enc(listId)}?api_key=${enc(key)}")
        .optJSONArray("items")?.objects()?.map { toItem(it, it.str("media_type").ifEmpty { "movie" }) } ?: emptyList()

    /** TMDB item -> IMDb id, so your add-ons can find streams for it. */
    suspend fun imdbId(key: String, item: Item): String {
        val media = if (item.type == "series") "tv" else "movie"
        return Net.obj("$API/$media/${item.tmdbId}/external_ids?api_key=${enc(key)}").str("imdb_id")
    }
}

/** Intro, recap and credits timestamps from TheIntroDB (free, no key needed to read). */
object Skips {
    suspend fun forVideo(imdbId: String, season: Int?, episode: Int?): List<Segment> {
        val q = StringBuilder("https://api.theintrodb.org/v4/media?imdb_id=${enc(imdbId)}")
        if (season != null && episode != null) q.append("&season=$season&episode=$episode")
        return try {
            val o = Net.obj(q.toString())
            listOf("intro", "recap", "credits", "preview").flatMap { kind ->
                o.optJSONArray(kind)?.objects()?.map {
                    Segment(kind, if (it.isNull("start_ms")) 0L else it.optLong("start_ms"), if (it.isNull("end_ms")) -1L else it.optLong("end_ms"))
                } ?: emptyList()
            }
        } catch (e: Exception) { emptyList() }
    }
}

/** Optional Stremio connection: import add-ons and library, and send progress back if wanted. */
object Stremio {
    private const val API = "https://api.strem.io/api/"
    private suspend fun call(method: String, body: JSONObject): Any? {
        val r = Net.obj(API + method, "POST", body.toString(), mapOf("Content-Type" to "application/json"))
        r.optJSONObject("error")?.let { throw IllegalStateException(it.optString("message", "Stremio error")) }
        return r.opt("result")
    }

    suspend fun login(email: String, password: String): String =
        (call("login", JSONObject().put("type", "Login").put("email", email).put("password", password).put("facebook", false)) as JSONObject).str("authKey")

    suspend fun addons(authKey: String): List<Addon> =
        ((call("addonCollectionGet", JSONObject().put("type", "AddonCollectionGet").put("authKey", authKey).put("update", true)) as JSONObject)
            .optJSONArray("addons")?.objects() ?: emptyList())
            .filter { it.has("manifest") && it.str("transportUrl").isNotEmpty() }
            .map { Addon(it.str("transportUrl"), it.getJSONObject("manifest")) }

    suspend fun library(authKey: String): List<LibItem> =
        ((call("datastoreGet", JSONObject().put("authKey", authKey).put("collection", "libraryItem").put("ids", JSONArray()).put("all", true)) as? JSONArray)?.objects() ?: emptyList())
            .filter { it.str("type") != "other" && it.str("_id").isNotEmpty() }
            .map {
                val st = it.optJSONObject("state") ?: JSONObject()
                LibItem(it.str("_id"), it.str("type"), it.str("name"), it.str("poster"), it.str("background"),
                    !it.optBoolean("removed") && !it.optBoolean("temp"), st.str("video_id").ifEmpty { null },
                    st.optLong("timeOffset"), st.optLong("duration"), emptyList(), st.str("lastWatched").ifEmpty { null })
            }

    suspend fun push(authKey: String, li: LibItem, done: Boolean) {
        val now = java.time.Instant.now().toString()
        val item = JSONObject().put("_id", li.itemId).put("name", li.name).put("type", li.type).put("poster", li.poster)
            .put("posterShape", "poster").put("background", li.background).put("logo", "").put("year", "")
            .put("removed", !li.inLibrary).put("temp", !li.inLibrary).put("_ctime", now).put("_mtime", now)
            .put("behaviorHints", JSONObject().put("defaultVideoId", JSONObject.NULL).put("featuredVideoId", JSONObject.NULL).put("hasScheduledVideos", false))
            .put("state", JSONObject().put("lastWatched", now).put("timeWatched", 0).put("timeOffset", li.positionMs)
                .put("overallTimeWatched", 0).put("timesWatched", if (done) 1 else 0).put("flaggedWatched", if (done && li.type == "movie") 1 else 0)
                .put("duration", li.durationMs).put("video_id", li.videoId ?: JSONObject.NULL).put("watched", JSONObject.NULL).put("noNotif", false))
        call("datastorePut", JSONObject().put("authKey", authKey).put("collection", "libraryItem").put("changes", JSONArray().put(item)))
    }
}

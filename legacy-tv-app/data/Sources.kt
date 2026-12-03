package com.janparma.marquee.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withPermit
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
            background = img(o.str("backdrop_path"), "w1280"), tmdbId = o.optInt("id"),
            release = o.str("release_date").ifEmpty { o.str("first_air_date") })
    }

    suspend fun get(key: String, path: String): JSONObject =
        Net.obj("$API/$path${if (path.contains("?")) "&" else "?"}api_key=${enc(key)}")

    suspend fun pages(key: String, path: String, n: Int): List<JSONObject> =
        (1..n).flatMap { p -> get(key, "$path${if (path.contains("?")) "&" else "?"}page=$p").optJSONArray("results")?.objects() ?: emptyList() }

    fun item(o: JSONObject, mt: String) = toItem(o, mt)

    /** "Because you watched": TMDB recommendations for your most recent titles, mixed together. */
    suspend fun recommended(key: String, recent: List<LibItem>, exclude: Set<String>): List<Item> = coroutineScope {
        val lists = recent.filter { it.itemId.startsWith("tt") }.take(6).map { li ->
            async {
                try {
                    val f = get(key, "find/${li.itemId}?external_source=imdb_id")
                    val hit = (if (li.type == "series") f.optJSONArray("tv_results") else f.optJSONArray("movie_results"))?.optJSONObject(0) ?: return@async emptyList<Item>()
                    val mt = if (li.type == "series") "tv" else "movie"
                    get(key, "$mt/${hit.optInt("id")}/recommendations").optJSONArray("results")?.objects()?.take(8)?.map { toItem(it, mt) } ?: emptyList()
                } catch (e: Exception) { emptyList() }
            }
        }.awaitAll()
        val seen = HashSet(exclude); val out = mutableListOf<Item>()
        for (i in 0 until 8) for (l in lists) l.getOrNull(i)?.let { if (seen.add(it.id)) out += it }
        out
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

/**
 * Before a title is suggested, your stream add-ons are asked whether a real copy exists.
 * Only titles with a 1080p, 2K or 4K stream that isn't a cinema cam recording are shown. Results are cached for hours.
 */
object Availability {
    enum class State { GOOD, CAM, LOW, NONE, UNKNOWN }
    data class Result(val state: State, val best: Int, val at: Long = System.currentTimeMillis())

    val CAM = Regex("(^|[\\s.\\-_\\[(])(cam|camrip|hdcam|ts|hdts|telesync|tc|hdtc|telecine|scr|dvdscr|screener|pdvd|predvd)(?=$|[\\s.\\-_\\])])", RegexOption.IGNORE_CASE)
    val TIER = listOf("", "720p", "1080p", "2K", "4K")
    fun tier(t: String): Int = when {
        Regex("2160p|\\b4k\\b|uhd", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 4
        Regex("1440p|\\b2k\\b", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 3
        Regex("1080p|\\bfhd\\b", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 2
        Regex("720p", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 1
        else -> 0
    }
    fun text(s: Stream) = listOf(s.name, s.title, s.filename).joinToString(" ")
    fun label(r: Result) = when (r.state) { State.GOOD -> TIER[r.best]; State.CAM -> "Cam quality only"; State.LOW -> "Only low quality so far"; State.NONE -> "Not available yet"; State.UNKNOWN -> "" }

    private val cache = java.util.concurrent.ConcurrentHashMap<String, Result>()
    private val imdbCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    // Small batches: stream add-ons refuse bursts of requests.
    private val gate = kotlinx.coroutines.sync.Semaphore(3)

    fun hasStreamAddons(addons: List<Addon>) = addons.any { a ->
        val res = a.manifest.optJSONArray("resources") ?: return@any false
        (0 until res.length()).any { i -> val r = res.get(i); (if (r is JSONObject) r.str("name") else r.toString()) == "stream" }
    }

    suspend fun check(addons: List<Addon>, type: String, id: String): Result {
        cache[id]?.let { if (System.currentTimeMillis() - it.at < (if (it.state == State.GOOD) 12 else 4) * 3_600_000L) return it }
        return gate.withPermit {
            val vid = if (type == "series") "$id:1:1" else id
            var best = 0; var cam = false; var any = false; var unstated = false
            val answers = coroutineScope {
                addons.filter { Addons.supports(it, "stream", type, vid) }.map { a ->
                    async {
                        withTimeoutOrNull(12_000) {
                            try { Net.obj("${a.base}/stream/$type/${enc(vid)}.json").optJSONArray("streams")?.objects() } catch (e: Exception) { null }
                        }
                    }
                }.awaitAll()
            }
            // If no add-on answered (busy or offline) we can't tell, so the title stays and the result isn't remembered.
            if (answers.all { it == null }) return@withPermit Result(State.UNKNOWN, 0)
            answers.filterNotNull().flatten().forEach { s ->
                if (s.str("url").isEmpty()) return@forEach
                any = true
                val t = listOf(s.str("name"), s.str("title"), s.str("description"), s.optJSONObject("behaviorHints")?.str("filename") ?: "").joinToString(" ")
                if (CAM.containsMatchIn(t)) { cam = true; return@forEach }
                val q = tier(t); if (q == 0) unstated = true; best = maxOf(best, q)
            }
            val r = Result(when { best >= 2 -> State.GOOD; !any -> State.NONE; unstated -> State.UNKNOWN; best == 1 -> State.LOW; cam -> State.CAM; else -> State.NONE }, best)
            cache[id] = r
            r
        }
    }

    fun notYetOut(item: Item) = item.release.isNotEmpty() && item.release > java.time.LocalDate.now().toString()

    /** Null only when we're sure it shouldn't be suggested (not out, nothing yet, cam only, only 720p). Otherwise the item, with a quality badge when known. */
    suspend fun filter(addons: List<Addon>, tmdbKey: String, item: Item): Item? {
        if (!hasStreamAddons(addons)) return item
        if (notYetOut(item)) return null
        return try {
            val id = if (item.tmdbId != 0) imdbCache.getOrPut("${item.type}${item.tmdbId}") { Tmdb.imdbId(tmdbKey, item) } else item.id
            if (id.isEmpty()) return item
            val r = check(addons, item.type, id)
            when (r.state) { State.GOOD -> item.copy(badge = TIER[r.best]); State.UNKNOWN -> item; else -> null }
        } catch (e: Exception) { item }
    }
}

/** Award winners and nominees from Wikidata (free, kept up to date by the Wikipedia community), with IMDb ids. */
object Awards {
    const val BEST_PICTURE = "Q102427"; const val INTERNATIONAL = "Q105304"; const val DOCUMENTARY = "Q111332"
    const val PALME = "Q179808"; const val LION = "Q209459"; const val BEAR = "Q154590"; const val BAFTA = "Q139184"
    data class Film(val id: String, val name: String, val year: Int, val won: Boolean)
    private val cache = HashMap<String, Pair<Long, List<Film>>>()

    suspend fun list(q: String, nominees: Boolean): List<Film> {
        val key = q + nominees
        cache[key]?.let { if (System.currentTimeMillis() - it.first < 24 * 3_600_000L) return it.second }
        val won = "{ ?film p:P166 ?st. ?st ps:P166 wd:$q. OPTIONAL { ?st pq:P585 ?d } BIND(true AS ?won) }"
        val nom = "{ ?film p:P1411 ?st. ?st ps:P1411 wd:$q. OPTIONAL { ?st pq:P585 ?d } BIND(false AS ?won) }"
        val sparql = "SELECT ?imdb ?filmLabel ?year ?won WHERE { ${if (nominees) "$won UNION $nom" else won} ?film wdt:P345 ?imdb. BIND(YEAR(?d) AS ?year) OPTIONAL { ?film rdfs:label ?filmLabel FILTER(LANG(?filmLabel) = \"en\") } }"
        val r = Net.obj("https://query.wikidata.org/sparql?format=json&query=${enc(sparql)}", headers = mapOf("Accept" to "application/sparql-results+json"))
        val byId = LinkedHashMap<String, Film>()
        r.optJSONObject("results")?.optJSONArray("bindings")?.objects()?.forEach { b ->
            val id = b.optJSONObject("imdb")?.str("value") ?: return@forEach
            if (!Regex("^tt\\d+$").matches(id)) return@forEach
            val w = b.optJSONObject("won")?.str("value") == "true"
            val y = b.optJSONObject("year")?.str("value")?.toIntOrNull() ?: 0
            val prev = byId[id]
            byId[id] = Film(id, b.optJSONObject("filmLabel")?.str("value") ?: id, if (y != 0) y else prev?.year ?: 0, w || prev?.won == true)
        }
        val out = byId.values.sortedWith(compareByDescending<Film> { it.year }.thenByDescending { it.won })
        cache[key] = System.currentTimeMillis() to out
        return out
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

package com.janparma.marquee.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Everything the screens show, kept in memory and backed by your Supabase account. */
object Repo {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private const val CINEMETA = "https://v3-cinemeta.strem.io/manifest.json"
    private val DEFAULT_ADDONS = listOf(CINEMETA, "https://opensubtitles-v3.strem.io/manifest.json")
    private val PROVIDERS = listOf(8 to "Netflix", 337 to "Disney+", 350 to "Apple TV+", 531 to "Paramount+", 119 to "Prime Video", 230 to "Crave")
    private val COLORS = listOf("#e5383b", "#5bd38b", "#7aa7ff", "#f2c14e", "#c792ea", "#ff9f6b")

    var profiles by mutableStateOf<List<Profile>>(emptyList())
    var profile by mutableStateOf<Profile?>(null)
    var addons by mutableStateOf<List<Addon>>(emptyList())
    var rows by mutableStateOf<List<HomeRow>>(emptyList())
    var tmdbKey by mutableStateOf("")
    val library = mutableStateMapOf<String, LibItem>()
    /** Shelf contents by row id, so going back to Home is instant. */
    val rowCache = mutableStateMapOf<String, List<Item>>()
    private val metaCache = HashMap<String, Meta>()

    // ---------- account ----------
    suspend fun loadAccount() {
        val s = Supa.select("settings", "select=*").firstOrNull()
            ?: Supa.insert("settings", JSONArray().put(JSONObject())).first()
        tmdbKey = s.str("tmdb_key")
        profiles = Supa.select("profiles", "select=*&order=position").map { Profile.from(it) }
        if (profiles.isEmpty()) profiles = listOf(createProfile((Supa.email ?: "Me").substringBefore("@").replaceFirstChar { it.uppercase() }))
        Supa.Live.onChange = { table -> scope.launch { onRemoteChange(table) } }
        Supa.Live.start()
    }

    suspend fun createProfile(name: String): Profile {
        val p = Profile.from(Supa.insert("profiles", JSONArray().put(JSONObject().put("name", name)
            .put("color", COLORS[profiles.size % COLORS.size]).put("position", profiles.size))).first())
        ensureDefaults(p)
        return p
    }

    private suspend fun ensureDefaults(p: Profile) {
        if (Supa.select("addons", "select=id&profile_id=${Supa.eq(p.id)}").isEmpty()) {
            val arr = JSONArray()
            DEFAULT_ADDONS.forEachIndexed { i, u ->
                try { arr.put(JSONObject().put("profile_id", p.id).put("transport_url", u).put("manifest", Net.obj(u)).put("position", i)) } catch (e: Exception) { }
            }
            if (arr.length() > 0) Supa.insert("addons", arr)
        }
        if (Supa.select("home_rows", "select=id&profile_id=${Supa.eq(p.id)}").isEmpty()) {
            val def = mutableListOf(Triple("continue", "Continue watching", JSONObject()), Triple("trending", "Trending this week", JSONObject()))
            PROVIDERS.forEach { (id, n) -> def += Triple("service", "Popular on $n", JSONObject().put("provider", id).put("media", "tv")) }
            def += Triple("catalog", "Popular movies", JSONObject().put("addon", CINEMETA).put("type", "movie").put("id", "top"))
            def += Triple("catalog", "Popular shows", JSONObject().put("addon", CINEMETA).put("type", "series").put("id", "top"))
            val arr = JSONArray()
            def.forEachIndexed { i, (k, t, c) -> arr.put(JSONObject().put("profile_id", p.id).put("kind", k).put("title", t).put("config", c).put("position", i)) }
            Supa.insert("home_rows", arr)
        }
    }

    suspend fun selectProfile(p: Profile) {
        profile = p
        rowCache.clear(); library.clear()
        ensureDefaults(p)
        loadAddons(); loadRows()
        Supa.select("library", "select=*&profile_id=${Supa.eq(p.id)}&order=last_watched.desc.nullslast&limit=2000")
            .map { LibItem.from(it) }.forEach { library[it.itemId] = it }
    }

    private suspend fun loadAddons() {
        val p = profile ?: return
        addons = Supa.select("addons", "select=*&profile_id=${Supa.eq(p.id)}&order=position").map { Addon(it.str("transport_url"), it.getJSONObject("manifest")) }
    }

    private suspend fun loadRows() {
        val p = profile ?: return
        val fresh = Supa.select("home_rows", "select=*&profile_id=${Supa.eq(p.id)}&order=position").map { HomeRow.from(it) }
        // Drop cached shelves whose settings changed.
        val old = rows.associateBy { it.id }
        fresh.forEach { r -> if (old[r.id]?.config?.toString() != r.config.toString()) rowCache.remove(r.id) }
        rows = fresh
    }

    private suspend fun onRemoteChange(table: String) {
        try {
            when (table) {
                "home_rows" -> loadRows()
                "addons" -> { loadAddons(); rowCache.clear() }
                "settings" -> { tmdbKey = Supa.select("settings", "select=*").firstOrNull()?.str("tmdb_key") ?: tmdbKey; rowCache.clear() }
                "profiles" -> {
                    profiles = Supa.select("profiles", "select=*&order=position").map { Profile.from(it) }
                    profile = profiles.find { it.id == profile?.id } ?: profile
                }
            }
        } catch (e: Exception) { }
    }

    // ---------- shelves ----------
    fun continueWatching(): List<Item> = library.values
        .filter { it.positionMs > 0 && it.lastWatched != null }
        .sortedByDescending { it.lastWatched }
        .take(25)
        .map { li ->
            val ep = li.videoId?.split(":")
            Item(li.itemId, li.type, li.name, li.poster, li.background,
                subtitle = if (li.type == "series" && ep?.size == 3) "S${ep[1]} E${ep[2]}" else "", progress = li.progress)
        }

    suspend fun rowItems(r: HomeRow): List<Item> {
        if (r.kind == "continue") return continueWatching()
        rowCache[r.id]?.let { return it }
        val c = r.config
        val items: List<Item> = try {
            when (r.kind) {
                "trending" -> if (tmdbKey.isEmpty()) emptyList() else Tmdb.trending(tmdbKey)
                "service" -> if (tmdbKey.isEmpty()) emptyList() else Tmdb.provider(tmdbKey, c.optInt("provider"), c.optString("media", "tv"))
                "tmdb_list" -> if (tmdbKey.isEmpty()) emptyList() else Tmdb.list(tmdbKey, c.str("listId"))
                "catalog" -> {
                    val a = addons.find { it.url == c.str("addon") } ?: Addon(c.str("addon"), JSONObject())
                    Addons.catalog(a, c.str("type"), c.str("id"))
                }
                "mylist" -> c.optJSONArray("items")?.objects()?.map { Item(it.str("id"), it.str("type"), it.str("name"), it.str("poster")) } ?: emptyList()
                else -> emptyList()
            }
        } catch (e: Exception) { emptyList() }
        // Only suggest titles that can be watched in 1080p or better right now.
        val shown = if (r.kind in listOf("trending", "service", "tmdb_list", "catalog")) coroutineScope {
            items.take(30).map { async { Availability.filter(addons, tmdbKey, it) } }.awaitAll().filterNotNull()
        } else items
        rowCache[r.id] = shown
        return shown
    }

    // ---------- home: continue, trending, recommended ----------
    data class Section(val id: String, val title: String, val wide: Boolean = false, val raw: Boolean = false, val load: suspend () -> List<Item>)

    private suspend fun cinemetaTop(type: String): List<Item> = try {
        val a = Addon(CINEMETA, JSONObject())
        Addons.catalog(a, type, "top") + (try { Addons.catalog(a, type, "top", "skip=100") } catch (e: Exception) { emptyList() })
    } catch (e: Exception) { emptyList() }

    fun homeSections(): List<Section> = listOf(
        Section("continue", "Continue watching", wide = true, raw = true) { continueWatching() },
        Section("trend", "Trending this week") {
            if (tmdbKey.isEmpty()) emptyList() else Tmdb.pages(tmdbKey, "trending/all/week", 3).filter { it.str("media_type") != "person" }.map { Tmdb.item(it, "movie") }
        },
        // Popular with everyone right now, not based on your history: recent movies out on streaming, by popularity.
        Section("tmov", "Trending movies") {
            if (tmdbKey.isEmpty()) cinemetaTop("movie")
            else Tmdb.pages(tmdbKey, "discover/movie?watch_region=CA&with_watch_monetization_types=flatrate|rent|buy&sort_by=popularity.desc&vote_count.gte=50&primary_release_date.gte=${java.time.LocalDate.now().minusMonths(18)}", 3).map { Tmdb.item(it, "movie") }
        },
        Section("ttv", "Trending shows") { if (tmdbKey.isEmpty()) cinemetaTop("series") else Tmdb.pages(tmdbKey, "trending/tv/week", 3).map { Tmdb.item(it, "tv") } },
        Section("rec", "Recommended for you") {
            if (tmdbKey.isEmpty()) emptyList() else Tmdb.recommended(tmdbKey, library.values.filter { it.lastWatched != null }.sortedByDescending { it.lastWatched }, library.keys.toSet())
        }
    )

    /** Loads a section and keeps only titles available in 1080p or better. Cached so Home is instant next time. */
    suspend fun sectionItems(s: Section): List<Item> {
        if (s.raw) return s.load()
        rowCache["home/${s.id}"]?.let { return it }
        val items = try { s.load() } catch (e: Exception) { emptyList() }
        val ok = coroutineScope { items.distinctBy { it.id }.filterNot { Availability.notYetOut(it) }.take(45).map { async { Availability.filter(addons, tmdbKey, it) } }.awaitAll().filterNotNull().take(30) }
        rowCache["home/${s.id}"] = ok
        return ok
    }

    // ---------- browse: categories on the left ----------
    data class Category(val id: String, val title: String, val sub: String, val award: String = "", val nominees: Boolean = false, val raw: Boolean = false, val load: (suspend () -> List<Item>)? = null)
    data class Group(val name: String, val items: List<Category>)

    private suspend fun mixed(path: (String) -> String, n: Int): List<Item> = coroutineScope {
        val tv = async { Tmdb.pages(tmdbKey, path("tv"), n).map { Tmdb.item(it, "tv") } }
        val mv = async { Tmdb.pages(tmdbKey, path("movie"), n).map { Tmdb.item(it, "movie") } }
        val a = tv.await(); val b = mv.await()
        (0 until maxOf(a.size, b.size)).flatMap { listOfNotNull(a.getOrNull(it), b.getOrNull(it)) }
    }

    fun categories(): List<Group> {
        val g = mutableListOf<Group>()
        val awards = (Group("Awards", listOf(
            Category("osc-bp", "Oscars: Best Picture", "Winners and nominees, by ceremony year", Awards.BEST_PICTURE, nominees = true),
            Category("osc-int", "Oscars: International Feature", "Winners and nominees, by ceremony year", Awards.INTERNATIONAL, nominees = true),
            Category("osc-doc", "Oscars: Documentary", "Winners and nominees", Awards.DOCUMENTARY, nominees = true),
            Category("palme", "Cannes: Palme d'Or", "Every winner of the top prize at Cannes", Awards.PALME),
            Category("lion", "Venice: Golden Lion", "Every winner of the top prize at Venice", Awards.LION),
            Category("bear", "Berlin: Golden Bear", "Every winner of the top prize at Berlin", Awards.BEAR),
            Category("bafta", "BAFTA: Best Film", "British Academy winners", Awards.BAFTA)
        )))
        var critics: Group? = null
        if (tmdbKey.isNotEmpty()) {
            critics = Group("Critics' picks", listOf(
                Category("top-mov", "Top rated movies", "Highest rated of all time") { Tmdb.pages(tmdbKey, "movie/top_rated", 3).map { Tmdb.item(it, "movie") } },
                Category("top-int", "Top rated international films", "Highest rated films not in English") {
                    Tmdb.pages(tmdbKey, "discover/movie?sort_by=vote_average.desc&vote_count.gte=800", 6).filter { it.str("original_language") != "en" }.map { Tmdb.item(it, "movie") }
                },
                Category("top-tv", "Top rated shows", "Highest rated series of all time") { Tmdb.pages(tmdbKey, "tv/top_rated", 3).map { Tmdb.item(it, "tv") } }
            ))
            g += Group("Genres", listOf(28 to "Action", 35 to "Comedy", 18 to "Drama", 80 to "Crime", 53 to "Thriller", 27 to "Horror", 878 to "Sci-fi", 10749 to "Romance", 16 to "Animation", 99 to "Documentary").map { (id, n) ->
                Category("gen-$id", n, "Popular, well-reviewed ${n.lowercase()} movies") { Tmdb.pages(tmdbKey, "discover/movie?with_genres=$id&sort_by=popularity.desc&vote_count.gte=300", 3).map { Tmdb.item(it, "movie") } }
            })
            g += Group("Streaming services", listOf(8 to "Netflix", 337 to "Disney+", 350 to "Apple TV+", 119 to "Prime Video", 531 to "Paramount+", 230 to "Crave", 1899 to "Max").map { (id, n) ->
                Category("svc-$id", n, "Popular on $n in Canada") { mixed({ mt -> "discover/$mt?with_watch_providers=$id&watch_region=CA&sort_by=popularity.desc" }, 2) }
            })
        }
        g += awards
        critics?.let { g += it }
        val mine = rows.filter { it.kind !in listOf("continue", "trending") && !(needsTmdb(it)) }
        if (mine.isNotEmpty()) g += Group("Your lists", mine.map { r -> Category("row-${r.id}", r.title, "Added in the control panel", raw = r.kind == "mylist") { rowItems(r) } })
        return g
    }

    fun needsTmdb(r: HomeRow) = r.kind in listOf("trending", "service", "tmdb_list") && tmdbKey.isEmpty()

    // ---------- details ----------
    suspend fun resolve(item: Item): Item {
        if (item.tmdbId == 0) return item
        val imdb = Tmdb.imdbId(tmdbKey, item)
        if (imdb.isEmpty()) throw IllegalStateException("Couldn't match this title to your add-ons")
        return item.copy(id = imdb)
    }

    suspend fun meta(type: String, id: String): Meta =
        metaCache["$type/$id"] ?: Addons.meta(addons, type, id).also { metaCache["$type/$id"] = it }

    // ---------- library and progress ----------
    suspend fun saveProgress(meta: Meta, videoId: String, posMs: Long, durMs: Long, ended: Boolean) {
        val p = profile ?: return
        val old = library[meta.id]
        val done = ended || (durMs > 0 && posMs.toFloat() / durMs > 0.92f)
        val watched = (old?.watched ?: emptyList()).let { if (done && !it.contains(videoId)) it + videoId else it }
        val li = LibItem(meta.id, meta.type, meta.name, meta.poster, meta.background, old?.inLibrary ?: false,
            videoId, if (done) 0 else posMs, durMs, watched, java.time.Instant.now().toString())
        library[meta.id] = li
        try { Supa.upsert("library", JSONArray().put(li.toJson(p.id)), "profile_id,item_id") } catch (e: Exception) { }
        p.stremio?.let { s -> if (s.optBoolean("sync")) try { Stremio.push(s.str("authKey"), li, done) } catch (e: Exception) { } }
    }

    suspend fun toggleLibrary(meta: Meta): Boolean {
        val p = profile ?: return false
        val old = library[meta.id]
        val li = (old ?: LibItem(meta.id, meta.type, meta.name, meta.poster, meta.background, false, null, 0, 0, emptyList(), null))
            .copy(inLibrary = !(old?.inLibrary ?: false))
        library[meta.id] = li
        Supa.upsert("library", JSONArray().put(li.toJson(p.id)), "profile_id,item_id")
        return li.inLibrary
    }

    suspend fun addToList(row: HomeRow, meta: Meta) {
        val items = row.config.optJSONArray("items") ?: JSONArray()
        if (items.objects().any { it.str("id") == meta.id }) return
        items.put(JSONObject().put("id", meta.id).put("type", meta.type).put("name", meta.name).put("poster", meta.poster))
        Supa.update("home_rows", "id=${Supa.eq(row.id)}", JSONObject().put("config", JSONObject(row.config.toString()).put("items", items)))
        rowCache.remove(row.id); loadRows()
    }

    // ---------- Stremio import from the TV ----------
    suspend fun importStremio(email: String?, password: String?, keepSync: Boolean): String {
        val p = profile ?: throw IllegalStateException("No profile")
        val authKey = if (email != null && password != null) Stremio.login(email.trim(), password) else p.stremio?.str("authKey") ?: throw IllegalStateException("Not connected")
        val st = Stremio.addons(authKey)
        val have = addons.map { it.url }.toSet()
        val newAddons = st.filter { it.url !in have }
        if (newAddons.isNotEmpty()) {
            val arr = JSONArray()
            newAddons.forEachIndexed { i, a -> arr.put(JSONObject().put("profile_id", p.id).put("transport_url", a.url).put("manifest", a.manifest).put("position", addons.size + i)) }
            Supa.upsert("addons", arr, "profile_id,transport_url")
        }
        val lib = Stremio.library(authKey)
        lib.chunked(300).forEach { chunk ->
            val arr = JSONArray(); chunk.forEach { arr.put(it.toJson(p.id)) }
            Supa.upsert("library", arr, "profile_id,item_id")
        }
        val link = JSONObject().put("authKey", authKey).put("email", email ?: p.stremio?.str("email") ?: "").put("sync", keepSync).put("lastImport", java.time.Instant.now().toString())
        Supa.update("profiles", "id=${Supa.eq(p.id)}", JSONObject().put("stremio", link))
        profile = p.copy(stremio = link)
        selectProfile(profile!!)
        return "Imported ${newAddons.size} add-ons and ${lib.size} titles"
    }
}

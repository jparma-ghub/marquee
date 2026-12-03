@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.janparma.marquee.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.janparma.marquee.MainActivity
import com.janparma.marquee.Nav
import com.janparma.marquee.Screen
import com.janparma.marquee.data.Addons
import com.janparma.marquee.data.Codec
import com.janparma.marquee.data.Item
import com.janparma.marquee.data.Meta
import com.janparma.marquee.data.Repo
import com.janparma.marquee.data.Stream
import com.janparma.marquee.data.Video
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun FocusRequester.safeFocus() = try { requestFocus() } catch (e: Exception) { }

// ======================= Detail =======================
@Composable
fun DetailScreen(nav: Nav, item: Item, autoPlay: Boolean) {
    var meta by remember(item.id) { mutableStateOf<Meta?>(null) }
    var error by remember(item.id) { mutableStateOf("") }
    var season by remember(item.id) { mutableStateOf<Int?>(null) }
    var avail by remember(item.id) { mutableStateOf<com.janparma.marquee.data.Availability.Result?>(null) }
    val scope = rememberCoroutineScope()
    val playFocus = remember { FocusRequester() }

    LaunchedEffect(item.id) {
        try {
            val resolved = Repo.resolve(item)
            val m = Repo.meta(resolved.type, resolved.id)
            meta = m
            val li = Repo.library[m.id]
            val cur = li?.videoId?.split(":")
            season = if (cur?.size == 3) cur[1].toIntOrNull() else m.videos.firstOrNull { it.season > 0 }?.season ?: m.videos.firstOrNull()?.season
            if (autoPlay) { nav.replaceTop(Screen.Detail(item, autoPlay = false)); nav.go(Screen.Streams(m, m.videos.find { it.id == li?.videoId })) }
        } catch (e: Exception) { error = e.message ?: "Couldn't open this title" }
    }
    LaunchedEffect(meta) {
        val mm = meta ?: return@LaunchedEffect
        delay(50); playFocus.safeFocus()
        if (com.janparma.marquee.data.Availability.hasStreamAddons(Repo.addons))
            avail = try { com.janparma.marquee.data.Availability.check(Repo.addons, mm.type, mm.id) } catch (e: Exception) { null }
    }

    val m = meta
    if (m == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(if (error.isEmpty()) "Loading ${item.name}…" else error, color = C.dim, fontSize = 20.sp)
                if (error.isNotEmpty()) Btn("Back") { nav.back() }
            }
        }
        return
    }
    val li = Repo.library[m.id]
    val seasons = m.videos.map { it.season }.distinct().sortedBy { if (it == 0) 999 else it }
    val eps = m.videos.filter { it.season == season }
    val resumeVideo = m.videos.find { it.id == li?.videoId }
    val firstVideo = resumeVideo ?: eps.firstOrNull() ?: m.videos.firstOrNull()
    val myLists = Repo.rows.filter { it.kind == "mylist" }

    Box(Modifier.fillMaxSize()) {
        Img(com.janparma.marquee.data.backdropFor(m.id, m.background, m.poster), Modifier.fillMaxWidth().height(560.dp), 1280, 720)
        Box(Modifier.fillMaxWidth().height(560.dp).background(heroScrim))
        Box(Modifier.fillMaxWidth().height(560.dp).background(bottomScrim))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 60.dp)) {
            item {
                Column(Modifier.padding(start = 48.dp, top = 110.dp, end = 48.dp).widthIn(max = 760.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(m.name, fontSize = 52.sp, fontWeight = FontWeight.ExtraBold, color = C.ink, lineHeight = 54.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOf(m.year, m.runtime, m.genres.take(3).joinToString(", "), if (m.rating.isNotEmpty()) "IMDb ${m.rating}" else "").filter { it.isNotEmpty() }.joinToString("   "), color = C.dim, fontSize = 16.sp)
                    avail?.let { a ->
                        val good = a.state == com.janparma.marquee.data.Availability.State.GOOD
                        Text(if (good) "Best available: ${com.janparma.marquee.data.Availability.label(a)}" else com.janparma.marquee.data.Availability.label(a),
                            color = if (good) C.ok else if (a.state == com.janparma.marquee.data.Availability.State.CAM) C.bad else C.warn, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                    Text(m.description, color = C.ink, fontSize = 17.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    if (li != null && li.positionMs > 0) ProgressBar(li.progress, Modifier.width(320.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
                        Btn(if (li != null && li.positionMs > 0) (resumeVideo?.let { "Resume S${it.season} E${it.episode}" } ?: "Resume") else "Play", Modifier.focusRequester(playFocus), primary = true) {
                            nav.go(Screen.Streams(m, if (m.type == "movie") null else firstVideo))
                        }
                        Btn(if (li?.inLibrary == true) "In library ✓" else "Add to library") { scope.launch { try { Repo.toggleLibrary(m) } catch (e: Exception) { } } }
                        myLists.take(3).forEach { r -> Btn("+ ${r.title}") { scope.launch { try { Repo.addToList(r, m) } catch (e: Exception) { } } } }
                    }
                }
            }
            if (seasons.isNotEmpty()) {
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 48.dp, vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(seasons) { s -> Chip(if (s == 0) "Specials" else "Season $s", s == season) { season = s } }
                    }
                }
                items(eps, key = { it.id }) { v -> EpisodeRow(v, li?.videoId == v.id, li?.progress ?: 0f, li?.watched?.contains(v.id) == true) { nav.go(Screen.Streams(m, v)) } }
            }
        }
    }
}

@Composable
private fun EpisodeRow(v: Video, current: Boolean, progress: Float, watched: Boolean, onClick: () -> Unit) {
    Tile(onClick, Modifier.padding(horizontal = 48.dp, vertical = 6.dp).widthIn(max = 1100.dp).fillMaxWidth(), scale = 1.02f, container = C.panel, focusedContainer = C.panel2) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(220.dp).aspectRatio(16f / 9f)) {
                Img(v.thumbnail, Modifier.fillMaxSize(), 352, 198)
                if (current && progress > 0f) ProgressBar(progress, Modifier.align(Alignment.BottomCenter).padding(8.dp).fillMaxWidth())
            }
            Column(Modifier.weight(1f)) {
                Text("${v.episode}. ${v.title.ifEmpty { "Episode ${v.episode}" }}", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = C.ink)
                if (watched) Text("Watched", color = C.ok, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(v.overview, color = C.dim, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

// ======================= Streams + codec check =======================
@Composable
fun StreamsScreen(nav: Nav, meta: Meta, video: Video?, onPlay: (Stream) -> Unit) {
    var streams by remember { mutableStateOf<List<Stream>>(emptyList()) }
    var done by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(meta.id, video?.id) {
        Addons.streams(Repo.addons, meta.type, video?.id ?: meta.id) { partial -> streams = partial }.also { streams = it }
        done = true
    }
    val ranked = remember(streams) { streams.map { it to Codec.analyse(it) }.sortedWith { a, b -> Codec.order.compare(a.second, b.second) } }
    LaunchedEffect(ranked.isNotEmpty()) { if (ranked.isNotEmpty()) { delay(50); first.safeFocus() } }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 48.dp, vertical = 40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text(meta.name + (video?.let { " · S${it.season} E${it.episode}" } ?: ""), fontSize = 34.sp, fontWeight = FontWeight.Bold, color = C.ink)
            Text(if (!done) "Asking your add-ons… ${streams.size} found so far" else if (streams.isEmpty()) "None of your add-ons have streams for this." else "${streams.size} streams. Best matches for your TV are on top.",
                color = C.dim, fontSize = 16.sp, modifier = Modifier.padding(top = 6.dp, bottom = 10.dp))
        }
        items(ranked.size) { i ->
            val (s, v) = ranked[i]
            val col = when (v.level) { Codec.Level.OK, Codec.Level.CONVERT -> C.ok; Codec.Level.WARN, Codec.Level.HANDOFF -> C.warn; Codec.Level.CAM, Codec.Level.NO -> C.bad }
            val label = when (v.level) { Codec.Level.OK -> "Plays here"; Codec.Level.CONVERT -> "Plays here, audio converted"; Codec.Level.WARN -> "Plays with a warning"; Codec.Level.HANDOFF -> "Opens backup player"; Codec.Level.CAM -> "Cam quality"; Codec.Level.NO -> "Can't play" }
            Tile({ onPlay(s) }, (if (i == 0) Modifier.focusRequester(first) else Modifier).widthIn(max = 1150.dp).fillMaxWidth(), scale = 1.015f, container = C.panel, focusedContainer = C.panel2) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s.name.replace("\n", " "), fontWeight = FontWeight.Bold, fontSize = 17.sp, color = C.ink, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        v.badges.forEach { b -> Text(b, Modifier.padding(start = 6.dp).background(C.bg).padding(horizontal = 8.dp, vertical = 3.dp), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = C.ink) }
                    }
                    Text(s.title, color = C.dim, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text("$label: ${v.message}", color = col, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)); Btn("Back") { nav.back() } }
    }
}

// ======================= Library =======================
@Composable
fun LibraryScreen(nav: Nav) {
    var filter by remember { mutableStateOf("continue") }
    val all = Repo.library.values.toList()
    val items = when (filter) {
        "continue" -> Repo.continueWatching()
        else -> all.filter { it.inLibrary && (filter == "all" || it.type == filter) }
            .sortedByDescending { it.lastWatched ?: "" }
            .map { Item(it.itemId, it.type, it.name, it.poster, it.background, progress = it.progress) }
    }
    Column(Modifier.fillMaxSize()) {
        TopBar(nav, "library")
        Row(Modifier.padding(start = 48.dp, top = 24.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf("continue" to "Continue watching", "series" to "Shows", "movie" to "Movies", "all" to "Everything").forEach { (k, n) -> Chip(n, filter == k) { filter = k } }
        }
        if (items.isEmpty()) Text("Nothing here yet. Import from Stremio in Settings, or add titles from any detail page.", Modifier.padding(48.dp), color = C.dim, fontSize = 18.sp)
        LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(48.dp), horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            items(items.distinctBy { it.id }, key = { it.id }) { x -> Poster(x) { nav.go(Screen.Detail(x, autoPlay = filter == "continue")) } }
        }
    }
}

// ======================= Search =======================
@Composable
fun SearchScreen(nav: Nav) {
    var q by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Pair<String, List<Item>>>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(50); field.safeFocus() }
    LaunchedEffect(q) {
        if (q.trim().length < 2) { results = emptyList(); return@LaunchedEffect }
        delay(500); busy = true
        results = try { Addons.search(Repo.addons, q.trim()) } catch (e: Exception) { emptyList() }
        busy = false
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 60.dp)) {
        item { TopBar(nav, "search") }
        item { Field("Search movies and shows", q, { q = it }, modifier = Modifier.padding(start = 48.dp, top = 24.dp).width(600.dp).focusRequester(field)) }
        if (busy) item { Text("Searching your add-ons…", Modifier.padding(48.dp), color = C.dim) }
        results.forEach { (title, list) ->
            item(key = title) {
                SectionTitle(title)
                LazyRow(contentPadding = PaddingValues(horizontal = 48.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    items(list.distinctBy { it.id }, key = { it.id }) { x -> Poster(x) { nav.go(Screen.Detail(x)) } }
                }
            }
        }
    }
}

// ======================= Settings =======================
@Composable
fun SettingsScreen(nav: Nav, onSignOut: () -> Unit) {
    val act = LocalContext.current as MainActivity
    val scope = rememberCoroutineScope()
    val p = Repo.profile
    var email by remember { mutableStateOf("") }
    var pw by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var keep by remember { mutableStateOf(p?.stremio?.optBoolean("sync", true) ?: true) }
    val caps = Codec.caps
    fun yes(b: Boolean) = if (b) "yes" else "no"

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 60.dp)) {
        item { TopBar(nav, "settings") }
        item {
            Column(Modifier.padding(start = 48.dp, top = 24.dp, end = 48.dp).widthIn(max = 900.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
                Panel("Manage from your phone or laptop") {
                    Text("Home rows, lists, add-ons, subtitles, skipping and profiles are all edited on the Marquee website. Changes show up here within seconds.", color = C.dim, fontSize = 16.sp)
                }
                Panel("Import from Stremio") {
                    val s = p?.stremio
                    if (s != null) Text("Connected to ${s.optString("email")}. Last import ${s.optString("lastImport").take(10)}.", color = C.dim, fontSize = 16.sp)
                    else {
                        Text("Optional. Copies your Stremio add-ons, library and watch progress into Marquee.", color = C.dim, fontSize = 16.sp)
                        Field("Stremio email", email, { email = it })
                        Field("Stremio password", pw, { pw = it }, password = true)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Chip(if (keep) "Keep syncing: on" else "Keep syncing: off", keep) { keep = !keep }
                        Btn(if (s != null) "Import again" else "Import", primary = true) {
                            msg = "Importing…"
                            scope.launch {
                                msg = try { Repo.importStremio(if (s == null) email else null, if (s == null) pw else null, keep) } catch (e: Exception) { "Import failed: ${e.message}" }
                                pw = ""
                            }
                        }
                    }
                    if (msg.isNotEmpty()) Text(msg, color = C.ink, fontSize = 15.sp)
                }
                Panel("Players for hard files") {
                    Text("The built-in player handles most files, including DTS and TrueHD audio. Files your TV can't decode open in one of these.", color = C.dim, fontSize = 16.sp)
                    listOf("com.brouken.player" to "Just Player", "org.videolan.vlc" to "VLC").forEach { (pkg, n) ->
                        val has = act.installed(pkg)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text("$n: ${if (has) "installed" else "not installed"}", color = if (has) C.ok else C.bad, fontSize = 16.sp, modifier = Modifier.width(280.dp))
                            if (!has) Btn("Install") { act.openStore(pkg) }
                        }
                    }
                    val pass = caps.optJSONObject("passthrough")
                    Text("${caps.optString("device")} decodes: 4K HEVC ${yes(caps.optBoolean("hevc"))}, HEVC 10-bit ${yes(caps.optBoolean("hevc10"))}, HDR10 ${yes(caps.optBoolean("hdr10"))}, Dolby Vision ${yes(caps.optBoolean("dv"))}, AV1 ${yes(caps.optBoolean("av1"))}. Sends to speakers: Dolby Digital Plus ${yes(pass?.optBoolean("eac3") == true)}, DTS ${yes(pass?.optBoolean("dts") == true)}.",
                        color = C.dim, fontSize = 15.sp)
                }
                Panel("Account") {
                    Text("Signed in as ${com.janparma.marquee.data.Supa.email ?: ""}. Profile: ${p?.name ?: ""}.", color = C.dim, fontSize = 16.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Btn("Switch profile") { nav.root(Screen.Profiles) }
                        Btn("Sign out") { onSignOut() }
                    }
                }
            }
        }
    }
}

@Composable
private fun Panel(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().background(C.panel, androidx.compose.foundation.shape.RoundedCornerShape(18.dp)).padding(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = C.ink)
        content()
    }
}

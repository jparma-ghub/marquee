@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.janparma.marquee

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.janparma.marquee.data.Addons
import com.janparma.marquee.data.Codec
import com.janparma.marquee.data.Item
import com.janparma.marquee.data.Meta
import com.janparma.marquee.data.Net
import com.janparma.marquee.data.Repo
import com.janparma.marquee.data.Skips
import com.janparma.marquee.data.Stream
import com.janparma.marquee.data.Supa
import com.janparma.marquee.data.Video
import com.janparma.marquee.ui.Btn
import com.janparma.marquee.ui.C
import com.janparma.marquee.ui.DetailScreen
import com.janparma.marquee.ui.Field
import com.janparma.marquee.ui.HomeScreen
import com.janparma.marquee.ui.LibraryScreen
import com.janparma.marquee.ui.MarqueeTheme
import com.janparma.marquee.ui.SearchScreen
import com.janparma.marquee.ui.SettingsScreen
import com.janparma.marquee.ui.StreamsScreen
import com.janparma.marquee.ui.Tile
import com.janparma.marquee.ui.hex
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

sealed class Screen {
    data object Loading : Screen()
    data object Auth : Screen()
    data object Profiles : Screen()
    data object Home : Screen()
    data object Library : Screen()
    data object Browse : Screen()
    data object Search : Screen()
    data object Settings : Screen()
    data class Detail(val item: Item, val autoPlay: Boolean = false) : Screen()
    data class Streams(val meta: Meta, val video: Video?) : Screen()
}

class Nav {
    val stack = mutableStateListOf<Screen>(Screen.Loading)
    val top: Screen get() = stack.last()
    fun go(s: Screen) { stack.add(s) }
    fun root(s: Screen) { stack.clear(); stack.add(s) }
    fun replaceTop(s: Screen) { stack[stack.lastIndex] = s }
    fun back(): Boolean { if (stack.size <= 1) return false; stack.removeAt(stack.lastIndex); return true }
}

class MainActivity : ComponentActivity() {
    private val nav = Nav()

    // What's playing, so the result can be saved and the next episode found.
    private var playingMeta: Meta? = null
    private var playingVideo: Video? = null
    private var playingStream: Stream? = null

    private val playerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val json = res.data?.getStringExtra("result") ?: return@registerForActivityResult
        onPlayerResult(JSONObject(json))
    }

    // Just Player returns "position"/"duration" (int); VLC returns "extra_position"/"extra_duration" (long).
    private val handoffLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val d = res.data ?: return@registerForActivityResult
        val pos = if (d.hasExtra("extra_position")) d.getLongExtra("extra_position", 0) else d.getIntExtra("position", 0).toLong()
        val dur = if (d.hasExtra("extra_duration")) d.getLongExtra("extra_duration", 0) else d.getIntExtra("duration", 0).toLong()
        val ended = d.getStringExtra("end_by") == "playback_completion"
        onPlayerResult(JSONObject().put("positionMs", pos).put("durationMs", dur).put("ended", ended))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Net.init(this); Supa.init(this)
        Codec.caps = Caps.detect(this)
        setContent { MarqueeTheme { App() } }
    }

    override fun onStop() { super.onStop(); Supa.Live.stop() }
    override fun onStart() { super.onStart(); if (Supa.signedIn && Repo.profile != null) Supa.Live.start() }

    @Composable
    private fun App() {
        BackHandler(enabled = nav.stack.size > 1) { nav.back() }
        LaunchedEffect(Unit) {
            if (!Supa.configured || !Supa.signedIn) { nav.root(Screen.Auth); return@LaunchedEffect }
            try { Repo.loadAccount(); nav.root(Screen.Profiles) } catch (e: Exception) { nav.root(Screen.Auth) }
        }
        Box(Modifier.fillMaxSize().background(C.bg)) {
            when (val s = nav.top) {
                Screen.Loading -> Text("Marquee", Modifier.align(Alignment.Center), fontSize = 40.sp, fontWeight = FontWeight.ExtraBold, color = C.ink)
                Screen.Auth -> AuthScreen()
                Screen.Profiles -> ProfilesScreen()
                Screen.Home -> HomeScreen(nav)
                Screen.Library -> LibraryScreen(nav)
                Screen.Browse -> com.janparma.marquee.ui.BrowseScreen(nav)
                Screen.Search -> SearchScreen(nav)
                Screen.Settings -> SettingsScreen(nav) { Supa.signOut(); nav.root(Screen.Auth) }
                is Screen.Detail -> DetailScreen(nav, s.item, s.autoPlay)
                is Screen.Streams -> StreamsScreen(nav, s.meta, s.video) { st -> play(s.meta, s.video, st) }
            }
        }
    }

    @Composable
    private fun AuthScreen() {
        var email by remember { mutableStateOf("") }
        var pw by remember { mutableStateOf("") }
        var msg by remember { mutableStateOf(if (Supa.configured) "" else "Setup needed: add your Supabase URL and key in Config.kt, then rebuild.") }
        val scope = rememberCoroutineScope()
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { try { first.requestFocus() } catch (e: Exception) { } }
        fun go(create: Boolean) = scope.launch {
            msg = if (create) "Creating your account…" else "Signing in…"
            try {
                if (create) Supa.signUp(email, pw) else Supa.signIn(email, pw)
                Repo.loadAccount(); nav.root(Screen.Profiles)
            } catch (e: Exception) { msg = e.message ?: "Something went wrong" }
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(Modifier.width(460.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row { Text("Mar", fontSize = 52.sp, fontWeight = FontWeight.ExtraBold, color = C.ink); Text("quee", fontSize = 52.sp, fontWeight = FontWeight.ExtraBold, color = C.red) }
                Text("Sign in with your Marquee account. It's the same one you use on the website.", color = C.dim, fontSize = 17.sp)
                Field("Email", email, { email = it }, modifier = Modifier.focusRequester(first))
                Field("Password", pw, { pw = it }, password = true)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Btn("Sign in", primary = true) { go(false) }
                    Btn("Create account") { go(true) }
                }
                if (msg.isNotEmpty()) Text(msg, color = C.bad, fontSize = 15.sp)
            }
        }
    }

    @Composable
    private fun ProfilesScreen() {
        val scope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        val first = remember { FocusRequester() }
        LaunchedEffect(Repo.profiles.size) { try { first.requestFocus() } catch (e: Exception) { } }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(36.dp)) {
                Text(if (busy) "Loading your library…" else "Who's watching?", fontSize = 46.sp, fontWeight = FontWeight.Bold, color = C.ink)
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Repo.profiles.forEachIndexed { i, p ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Tile({
                                if (busy) return@Tile
                                busy = true
                                scope.launch {
                                    try { Repo.selectProfile(p); nav.root(Screen.Home) } catch (e: Exception) { toast("Couldn't load: ${e.message}") }
                                    busy = false
                                }
                            }, Modifier.size(120.dp).then(if (i == 0) Modifier.focusRequester(first) else Modifier), radius = 26.dp, scale = 1.1f, container = hex(p.color), focusedContainer = hex(p.color)) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(p.name.take(1), fontSize = 48.sp, fontWeight = FontWeight.ExtraBold, color = C.bg) }
                            }
                            Text(p.name, Modifier.padding(top = 12.dp), color = C.dim, fontSize = 18.sp)
                        }
                    }
                }
                Text("Add or edit profiles on the website.", color = C.dim, fontSize = 15.sp, modifier = Modifier.widthIn(max = 500.dp))
            }
        }
    }

    fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    // ---------- playback ----------
    private fun handoffPackage(): String? {
        val pref = Repo.profile?.prefs?.optString("hand", "auto") ?: "auto"
        val all = listOf("com.brouken.player", "org.videolan.vlc")
        val order = if (pref == "auto") all else listOf(pref) + all.filter { it != pref }
        return order.firstOrNull { installed(it) }
    }

    fun installed(pkg: String) = try { packageManager.getPackageInfo(pkg, 0); true } catch (e: Exception) { false }

    fun openStore(pkg: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))) }
        catch (e: Exception) { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))) } catch (_: Exception) { } }
    }

    private fun startMs(meta: Meta, videoId: String): Long {
        val li = Repo.library[meta.id] ?: return 0
        return if (li.videoId == videoId) li.positionMs else 0
    }

    private fun handoff(meta: Meta, video: Video?, s: Stream, reason: String) {
        val pkg = handoffPackage() ?: run { toast("Install Just Player or VLC from Settings to play this file"); return }
        toast(reason)
        playingMeta = meta; playingVideo = video; playingStream = s
        val vid = video?.id ?: meta.id
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(s.url), "video/*"); setPackage(pkg)
            putExtra("title", meta.name); putExtra("return_result", true)
            if (pkg == "org.videolan.vlc") putExtra("position", startMs(meta, vid)) else putExtra("position", startMs(meta, vid).toInt())
        }
        try { handoffLauncher.launch(i) } catch (e: Exception) { toast("Couldn't open the backup player") }
    }

    fun play(meta: Meta, video: Video?, s: Stream) {
        val v = Codec.analyse(s)
        when (v.level) {
            Codec.Level.NO -> { toast(v.message); return }
            Codec.Level.HANDOFF -> { handoff(meta, video, s, v.message); return }
            Codec.Level.CONVERT, Codec.Level.WARN -> toast(v.message)
            else -> {}
        }
        playingMeta = meta; playingVideo = video; playingStream = s
        Repo.scope.launch {
            val vid = video?.id ?: meta.id
            val prefs = Repo.profile?.prefs ?: JSONObject()
            val subsStyle = prefs.optJSONObject("subs") ?: JSONObject()
            val lang = subsStyle.optString("lang", "eng")
            val subs = try { Addons.subtitles(Repo.addons, meta.type, vid, lang) } catch (e: Exception) { JSONArray() }
            val imdb = meta.id.takeIf { it.startsWith("tt") }
            val segs = if (imdb != null) Skips.forVideo(imdb, video?.season, video?.episode) else emptyList()
            val segArr = JSONArray(); segs.forEach { segArr.put(JSONObject().put("kind", it.kind).put("startMs", it.startMs).put("endMs", it.endMs)) }
            val cfg = JSONObject()
                .put("url", s.url).put("title", meta.name + (video?.let { " · S${it.season} E${it.episode}" } ?: ""))
                .put("videoId", vid).put("startMs", startMs(meta, vid))
                .put("headers", s.headers ?: JSONObject()).put("subs", subs).put("subStyle", subsStyle)
                .put("segments", segArr).put("autoSkip", prefs.optJSONObject("autoSkip") ?: JSONObject())
                .put("hasNext", nextVideo(meta, video) != null)
            playerLauncher.launch(Intent(this@MainActivity, PlayerActivity::class.java).putExtra("cfg", cfg.toString()))
        }
    }

    private fun nextVideo(meta: Meta, video: Video?): Video? {
        if (video == null) return null
        val list = meta.videos.filter { it.season > 0 }
        val i = list.indexOfFirst { it.id == video.id }
        return if (i >= 0) list.getOrNull(i + 1) else null
    }

    private fun onPlayerResult(r: JSONObject) {
        val meta = playingMeta ?: return
        val video = playingVideo
        val stream = playingStream
        Repo.scope.launch {
            val pos = r.optLong("positionMs"); val dur = r.optLong("durationMs")
            if (pos > 0 || r.optBoolean("ended")) Repo.saveProgress(meta, video?.id ?: meta.id, pos, dur, r.optBoolean("ended"))
            if (r.has("error") && stream != null) { handoff(meta, video, stream, "The built-in player couldn't play this, opening the backup player"); return@launch }
            if (r.optBoolean("next")) {
                val nv = nextVideo(meta, video) ?: return@launch
                toast("Up next: S${nv.season} E${nv.episode}")
                val streams = Addons.streams(Repo.addons, meta.type, nv.id) {}
                // Same release group first (like Stremio's binge mode), then the best playable stream.
                val pick = streams.firstOrNull { stream != null && stream.bingeGroup.isNotEmpty() && it.bingeGroup == stream.bingeGroup && it.url.isNotEmpty() }
                    ?: streams.filter { it.url.isNotEmpty() }.map { it to Codec.analyse(it) }
                        .filter { it.second.level != Codec.Level.CAM }.sortedWith { a, b -> Codec.order.compare(a.second, b.second) }.firstOrNull()?.first
                if (pick != null) play(meta, nv, pick) else nav.go(Screen.Streams(meta, nv))
            }
        }
    }
}

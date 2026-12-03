@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.janparma.marquee.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.janparma.marquee.Nav
import com.janparma.marquee.Screen
import com.janparma.marquee.data.HomeRow
import com.janparma.marquee.data.Item
import com.janparma.marquee.data.Repo
import kotlinx.coroutines.delay

/** Apple TV-style home: the hero art follows whatever poster you're on. */
@Composable
fun HomeScreen(nav: Nav) {
    val cw = Repo.continueWatching()
    var hero by remember { mutableStateOf(cw.firstOrNull()) }
    var shown by remember { mutableStateOf(hero) }
    // Wait a beat before swapping the big artwork, so fast scrolling stays smooth.
    LaunchedEffect(hero) { delay(280); shown = hero }

    Box(Modifier.fillMaxSize().background(C.bg)) {
        shown?.let { h ->
            Img(if (h.tmdbId != 0) h.background else com.janparma.marquee.data.backdropFor(h.id, h.background, h.poster), Modifier.fillMaxWidth().height(520.dp), 1280, 720)
            Box(Modifier.fillMaxWidth().height(520.dp).background(heroScrim))
            Box(Modifier.fillMaxWidth().height(520.dp).background(bottomScrim))
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 60.dp)) {
            item { TopBar(nav, "home") }
            item {
                Column(Modifier.padding(start = 48.dp, top = 40.dp, bottom = 24.dp).widthIn(max = 640.dp).height(230.dp), verticalArrangement = Arrangement.Bottom) {
                    val h = shown
                    if (h != null) {
                        Text(h.name, fontSize = 46.sp, fontWeight = FontWeight.ExtraBold, color = C.ink, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 48.sp)
                        if (h.subtitle.isNotEmpty()) Text(h.subtitle, fontSize = 18.sp, color = C.dim, modifier = Modifier.padding(top = 6.dp))
                        if (h.progress > 0f) ProgressBar(h.progress, Modifier.padding(top = 12.dp).width(300.dp))
                    } else {
                        Text("Welcome to Marquee", fontSize = 46.sp, fontWeight = FontWeight.ExtraBold, color = C.ink)
                        Text("Add rows and lists from the website on your phone. They'll show up here.", fontSize = 18.sp, color = C.dim, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }
            items(Repo.homeSections(), key = { it.id }) { sec ->
                Section(sec, nav) { hero = it }
            }
        }
    }
}

@Composable
private fun Section(sec: Repo.Section, nav: Nav, onFocusItem: (Item) -> Unit) {
    var items by remember(sec.id) { mutableStateOf(if (sec.raw) null else Repo.rowCache["home/${sec.id}"]) }
    LaunchedEffect(sec.id, Repo.addons, Repo.tmdbKey, Repo.library.size) { items = Repo.sectionItems(sec) }
    val list = items ?: return
    if (list.isEmpty()) return
    SectionTitle(sec.title)
    LazyRow(contentPadding = PaddingValues(horizontal = 48.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        items(list.distinctBy { it.id }, key = { it.id }) { x ->
            Poster(x, wide = sec.wide, onFocus = { onFocusItem(x) }) { nav.go(Screen.Detail(x, autoPlay = sec.id == "continue")) }
        }
    }
}

@Composable
private fun Shelf(row: HomeRow, nav: Nav, onFocusItem: (Item) -> Unit) {
    var items by remember(row.id, row.config.toString()) { mutableStateOf(Repo.rowCache[row.id]) }
    val live = if (row.kind == "continue") Repo.continueWatching() else null
    LaunchedEffect(row.id, row.config.toString(), Repo.addons, Repo.tmdbKey) {
        if (row.kind != "continue") items = Repo.rowItems(row)
    }
    val list = live ?: items
    if (Repo.needsTmdb(row)) return
    if (list == null) { SectionTitle(row.title, "loading"); Spacer(Modifier.height(230.dp)); return }
    if (list.isEmpty()) return
    val wide = row.kind == "continue"
    SectionTitle(row.title)
    LazyRow(contentPadding = PaddingValues(horizontal = 48.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        items(list.distinctBy { it.id }, key = { it.id }) { x ->
            Poster(x, wide = wide, onFocus = { onFocusItem(x) }) {
                if (row.kind == "continue") nav.go(Screen.Detail(x, autoPlay = true)) else nav.go(Screen.Detail(x))
            }
        }
    }
}

@Composable
fun TopBar(nav: Nav, current: String) {
    Row(Modifier.fillMaxWidth().padding(start = 48.dp, end = 48.dp, top = 22.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Marquee", fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = C.ink, modifier = Modifier.padding(end = 18.dp))
        listOf("home" to "Home", "browse" to "Browse", "library" to "Library", "search" to "Search", "settings" to "Settings").forEach { (k, label) ->
            Chip(label, k == current) {
                when (k) {
                    "home" -> nav.root(Screen.Home)
                    "browse" -> nav.root(Screen.Browse)
                    "library" -> nav.root(Screen.Library)
                    "search" -> nav.root(Screen.Search)
                    "settings" -> nav.root(Screen.Settings)
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Repo.profile?.let { p ->
            Tile({ nav.root(Screen.Profiles) }, radius = 12.dp, container = hex(p.color), focusedContainer = hex(p.color)) {
                Text(p.name.take(1), Modifier.padding(horizontal = 14.dp, vertical = 8.dp), fontWeight = FontWeight.ExtraBold, color = C.bg)
            }
        }
    }
}

@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.janparma.marquee.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.janparma.marquee.Nav
import com.janparma.marquee.Screen
import com.janparma.marquee.data.Availability
import com.janparma.marquee.data.Awards
import com.janparma.marquee.data.Item
import com.janparma.marquee.data.Repo
import kotlinx.coroutines.async

/** Categories on the left (awards, critics' picks, services, genres, your lists); titles on the right. */
@Composable
fun BrowseScreen(nav: Nav) {
    val groups = remember(Repo.tmdbKey, Repo.rows) { Repo.categories() }
    var cat by remember { mutableStateOf(lastCategory ?: groups.first().items.first()) }
    var year by remember { mutableStateOf<Int?>(null) }
    var years by remember { mutableStateOf<List<Int>>(emptyList()) }
    val shown = remember { mutableStateListOf<Item>() }
    var status by remember { mutableStateOf("Loading…") }

    LaunchedEffect(cat.id, year) {
        lastCategory = cat
        shown.clear(); status = "Loading…"
        val items: List<Item> = try {
            if (cat.award.isNotEmpty()) {
                val all = Awards.list(cat.award, cat.nominees)
                if (cat.nominees) {
                    years = all.map { it.year }.filter { it > 0 }.distinct().sortedDescending()
                    val y = year ?: years.firstOrNull()
                    all.filter { it.year == y }.map { Item(it.id, "movie", it.name, "https://images.metahub.space/poster/medium/${it.id}/img", subtitle = if (it.won) "Winner" else "") }
                } else {
                    years = emptyList()
                    all.map { Item(it.id, "movie", it.name, "https://images.metahub.space/poster/medium/${it.id}/img", subtitle = if (it.year > 0) "${it.year}" else "") }
                }
            } else { years = emptyList(); cat.load?.invoke() ?: emptyList() }
        } catch (e: Exception) { status = "Couldn't load this list"; return@LaunchedEffect }
        // Check availability in parallel, but reveal titles in list order as they're confirmed.
        val checks = items.take(120).map { if (cat.raw) async { it } else async { Availability.filter(Repo.addons, Repo.tmdbKey, it) } }
        for (c in checks) c.await()?.let { shown += it }
        status = if (shown.isEmpty()) "Nothing in this list is available in good quality right now." else ""
    }

    Column(Modifier.fillMaxSize()) {
        TopBar(nav, "browse")
        Row(Modifier.fillMaxSize().padding(top = 18.dp)) {
            LazyColumn(Modifier.width(300.dp).fillMaxHeight(), contentPadding = PaddingValues(start = 40.dp, end = 12.dp, bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                groups.forEach { g ->
                    item(key = "h-" + g.name) { Text(g.name, Modifier.padding(start = 12.dp, top = 16.dp, bottom = 6.dp), color = C.dim, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                    items(g.items, key = { it.id }) { c ->
                        Tile({ if (c.id != cat.id) { year = null; cat = c } }, Modifier.fillMaxWidth(), radius = 10.dp, scale = 1.02f,
                            container = if (c.id == cat.id) C.panel2 else androidx.compose.ui.graphics.Color.Transparent) {
                            Text(c.title, Modifier.padding(horizontal = 12.dp, vertical = 10.dp), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            Column(Modifier.fillMaxSize().padding(start = 20.dp, end = 40.dp)) {
                Text(cat.title, fontSize = 36.sp, fontWeight = FontWeight.ExtraBold, color = C.ink)
                Text(cat.sub, color = C.dim, fontSize = 15.sp)
                if (years.isNotEmpty()) LazyRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(years.take(40)) { y -> Chip("$y", y == (year ?: years.first())) { year = y } }
                }
                if (status.isNotEmpty() && shown.isEmpty()) Text(status, Modifier.padding(top = 24.dp), color = C.dim, fontSize = 17.sp)
                LazyVerticalGrid(GridCells.Adaptive(150.dp), contentPadding = PaddingValues(top = 20.dp, bottom = 40.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
                    items(shown.distinctBy { it.id }, key = { it.id }) { x -> Poster(x) { nav.go(Screen.Detail(x)) } }
                }
            }
        }
    }
}

/** Remembers the last category so coming back from a title lands where you were. */
private var lastCategory: Repo.Category? = null

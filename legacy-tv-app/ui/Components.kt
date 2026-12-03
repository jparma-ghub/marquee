@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.janparma.marquee.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.janparma.marquee.data.Item

object C {
    val bg = Color(0xFF0A0A0C)
    val panel = Color(0xFF16161A)
    val panel2 = Color(0xFF26262C)
    val ink = Color(0xFFF3EFE7)
    val dim = Color(0xFFA19D95)
    val red = Color(0xFFE5383B)
    val ok = Color(0xFF5BD38B)
    val warn = Color(0xFFF2C14E)
    val bad = Color(0xFFFF6B6B)
}

@Composable
fun MarqueeTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(background = C.bg, surface = C.panel, onSurface = C.ink, primary = C.ink, onPrimary = C.bg), content = content)
}

fun hex(s: String): Color = try { Color(android.graphics.Color.parseColor(s)) } catch (e: Exception) { C.red }

/** Posters are requested at the size they're drawn, which keeps scrolling smooth on TV chips. */
@Composable
fun Img(url: String, modifier: Modifier, w: Int, h: Int) {
    if (url.isEmpty()) { Box(modifier.background(C.panel2)); return }
    val ctx = LocalContext.current
    val req = remember(url) { ImageRequest.Builder(ctx).data(url).size(w, h).crossfade(false).build() }
    AsyncImage(model = req, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
}

/** Any focusable thing: lifts and gets a white edge when the remote lands on it. */
@Composable
fun Tile(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    radius: Dp = 12.dp,
    scale: Float = 1.06f,
    container: Color = C.panel2,
    focusedContainer: Color = C.ink,
    onFocus: () -> Unit = {},
    content: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(radius)
    Surface(
        onClick = onClick,
        modifier = modifier.onFocusChanged { if (it.isFocused) onFocus() },
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = scale),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(3.dp, C.ink), shape = shape)),
        colors = ClickableSurfaceDefaults.colors(containerColor = container, focusedContainerColor = focusedContainer, contentColor = C.ink, focusedContentColor = C.bg)
    ) { content() }
}

@Composable
fun Btn(label: String, modifier: Modifier = Modifier, primary: Boolean = false, onClick: () -> Unit) {
    Tile(onClick, modifier, radius = 12.dp, scale = 1.04f, container = if (primary) C.ink else C.panel2, focusedContainer = C.ink) {
        Text(label, Modifier.padding(horizontal = 22.dp, vertical = 12.dp), fontWeight = FontWeight.Bold, fontSize = 17.sp,
            color = if (primary) C.bg else androidx.compose.ui.graphics.Color.Unspecified)
    }
}

@Composable
fun Poster(item: Item, wide: Boolean = false, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    val w = if (wide) 300.dp else 150.dp
    Column(Modifier.width(w)) {
        Tile(onClick, Modifier.fillMaxWidth().aspectRatio(if (wide) 16f / 9f else 2f / 3f), radius = 12.dp, onFocus = onFocus, focusedContainer = C.panel2) {
            Box(Modifier.fillMaxSize()) {
                Img(if (wide) (if (item.tmdbId != 0) item.background else com.janparma.marquee.data.backdropFor(item.id, item.background, item.poster, "medium")) else com.janparma.marquee.data.bigPoster(item.poster),
                    Modifier.fillMaxSize(), if (wide) 480 else 240, if (wide) 270 else 360)
                if (item.poster.isEmpty() && item.background.isEmpty())
                    Text(item.name, Modifier.align(Alignment.BottomStart).padding(10.dp), fontWeight = FontWeight.Bold, color = C.ink)
                if (item.badge.isNotEmpty()) Text(item.badge, Modifier.align(Alignment.TopStart).padding(8.dp).background(Color(0xCC0A0A0C), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
                    fontSize = 12.sp, fontWeight = FontWeight.Bold, color = C.ink)
                if (item.progress > 0f) ProgressBar(item.progress, Modifier.align(Alignment.BottomCenter).padding(10.dp).fillMaxWidth())
            }
        }
        Text(if (item.subtitle.isNotEmpty()) "${item.subtitle} · ${item.name}" else item.name, Modifier.padding(top = 8.dp, start = 2.dp),
            color = C.dim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun ProgressBar(p: Float, modifier: Modifier) {
    Box(modifier.height(4.dp).clip(RoundedCornerShape(4.dp)).background(Color(0x55FFFFFF))) {
        Box(Modifier.fillMaxWidth(p).height(4.dp).background(C.red))
    }
}

val heroScrim = Brush.horizontalGradient(0f to Color(0xF20A0A0C), 0.45f to Color(0x990A0A0C), 0.8f to Color.Transparent)
val bottomScrim = Brush.verticalGradient(0.5f to Color.Transparent, 1f to C.bg)

/** Text box that works with the TV's on-screen keyboard. */
@Composable
fun Field(label: String, value: String, onChange: (String) -> Unit, password: Boolean = false, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier) {
        Text(label, color = C.dim, fontSize = 14.sp)
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            textStyle = TextStyle(color = C.ink, fontSize = 18.sp),
            cursorBrush = SolidColor(C.ink),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Email),
            modifier = Modifier.padding(top = 6.dp).fillMaxWidth().onFocusChanged { focused = it.isFocused }
                .clip(RoundedCornerShape(10.dp)).background(C.panel)
                .then(if (focused) Modifier.background(C.panel2) else Modifier)
                .padding(14.dp)
        )
    }
}

@Composable
fun Chip(label: String, on: Boolean, onClick: () -> Unit) {
    Tile(onClick, radius = 999.dp, scale = 1.04f, container = if (on) C.ink else C.panel) {
        Text(label, Modifier.padding(horizontal = 18.dp, vertical = 9.dp), fontWeight = FontWeight.SemiBold,
            color = if (on) C.bg else androidx.compose.ui.graphics.Color.Unspecified)
    }
}

val pagePad = PaddingValues(horizontal = 48.dp)
val gap = Arrangement.spacedBy(16.dp)

@Composable
fun SectionTitle(text: String, note: String = "") {
    Row(Modifier.padding(start = 48.dp, top = 18.dp, bottom = 4.dp), verticalAlignment = Alignment.Bottom) {
        Text(text, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = C.ink)
        if (note.isNotEmpty()) Text("  $note", fontSize = 14.sp, color = C.dim)
    }
}

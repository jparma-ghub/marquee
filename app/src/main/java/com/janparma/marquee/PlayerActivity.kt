@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.janparma.marquee

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import org.json.JSONObject

/**
 * Built-in player. ExoPlayer plus the FFmpeg audio decoder, so DTS, DTS-HD and TrueHD play
 * even when the TV can't decode them. Handles add-on subtitles, subtitle styling,
 * intro skipping and reports the position back so watch history syncs to Stremio.
 */
class PlayerActivity : ComponentActivity() {

    private lateinit var player: ExoPlayer
    private lateinit var view: PlayerView
    private lateinit var skipBtn: Button
    private lateinit var info: TextView
    private lateinit var cfg: JSONObject
    private val ui = Handler(Looper.getMainLooper())
    private data class Seg(val kind: String, val start: Long, val end: Long)
    private var segs = listOf<Seg>()
    private var autoSkip = JSONObject()
    private var hasNext = false
    private var nextRequested = false
    private val skipped = HashSet<Seg>()
    private var activeSeg: Seg? = null
    private var ended = false
    private var finished = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cfg = JSONObject(intent.getStringExtra("cfg") ?: "{}")
        autoSkip = cfg.optJSONObject("autoSkip") ?: JSONObject()
        hasNext = cfg.optBoolean("hasNext")
        cfg.optJSONArray("segments")?.let { a ->
            segs = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Seg(it.optString("kind"), it.optLong("startMs"), it.optLong("endMs", -1L)) }
        }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        view = PlayerView(this).apply {
            useController = true
            setShowSubtitleButton(true)
            controllerShowTimeoutMs = 4000
            keepScreenOn = true
        }
        root.addView(view, FrameLayout.LayoutParams(-1, -1))

        skipBtn = pill("Skip intro").apply {
            visibility = View.GONE
            setOnClickListener { activeSeg?.let { doSkip(it) }; visibility = View.GONE }
        }
        root.addView(skipBtn, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(48), dp(120)) })


        info = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setBackgroundColor(0xAA000000.toInt())
            setPadding(dp(16), dp(10), dp(16), dp(10))
            visibility = View.GONE
        }
        root.addView(info, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(48), dp(36), 0, 0) })
        setContentView(root)


        startPlayer()
        applySubtitleStyle()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (view.isControllerFullyVisible) view.hideController() else finishWithResult(null)
            }
        })
        ui.post(ticker)
    }

    private fun startPlayer() {
        val headers = HashMap<String, String>()
        cfg.optJSONObject("headers")?.let { h -> h.keys().forEach { headers[it] = h.getString(it) } }
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent("Marquee/1.0 (Android TV)")
            .setConnectTimeoutMs(20000)
            .setReadTimeoutMs(30000)
            .setDefaultRequestProperties(headers)

        // EXTENSION_RENDERER_MODE_ON: the TV's own decoders (and passthrough to a soundbar) come first,
        // FFmpeg takes over only for audio the TV can't handle.
        val renderers = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)

        player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http))
            .build()
        view.player = player

        val lang = cfg.optJSONObject("subStyle")?.optString("lang", "eng") ?: "eng"
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredTextLanguage(lang)
            .setPreferredAudioLanguage("eng")
            .build()

        val subs = ArrayList<MediaItem.SubtitleConfiguration>()
        cfg.optJSONArray("subs")?.let { arr ->
            for (i in 0 until arr.length()) {
                val s = arr.optJSONObject(i) ?: continue
                val u = s.optString("url")
                if (u.isEmpty()) continue
                val mime = when {
                    u.contains(".vtt", true) -> MimeTypes.TEXT_VTT
                    u.contains(".ass", true) || u.contains(".ssa", true) -> MimeTypes.TEXT_SSA
                    else -> MimeTypes.APPLICATION_SUBRIP
                }
                subs.add(
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(u))
                        .setMimeType(mime)
                        .setLanguage(s.optString("lang"))
                        .setLabel("${s.optString("lang")} ${i + 1}")
                        .setId("sub$i")
                        .build()
                )
            }
        }

        val item = MediaItem.Builder()
            .setUri(cfg.optString("url"))
            .setSubtitleConfigurations(subs)
            .build()

        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                finishWithResult("${error.errorCodeName}: ${error.message ?: ""}")
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) { ended = true; nextRequested = hasNext && autoSkip.optBoolean("credits"); finishWithResult(null) }
            }
        })

        player.setMediaItem(item, cfg.optLong("startMs", 0L))
        player.prepare()
        player.playWhenReady = true
        toastText(cfg.optString("title"))
    }

    private fun applySubtitleStyle() {
        val st = cfg.optJSONObject("subStyle") ?: return
        val sv: SubtitleView = view.subtitleView ?: return
        val fg = parseColor(st.optString("color", "#ffffff"), Color.WHITE)
        val bgRaw = st.optString("bg", "none")
        val bg = when (bgRaw) { "none" -> Color.TRANSPARENT; "solid" -> Color.BLACK; "soft" -> 0x8C000000.toInt(); else -> parseColor(bgRaw, 0x8C000000.toInt()) }
        val edge = if (bgRaw == "none") CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_NONE
        sv.setApplyEmbeddedStyles(false)
        sv.setApplyEmbeddedFontSizes(false)
        sv.setStyle(CaptionStyleCompat(fg, bg, Color.TRANSPARENT, edge, Color.BLACK, Typeface.DEFAULT_BOLD))
        val size = st.optString("size", "1").toFloatOrNull() ?: 1f
        sv.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * size)
        sv.setBottomPaddingFraction(0.08f)
    }

    private fun parseColor(v: String, fallback: Int): Int = try {
        when {
            v.startsWith("rgba") -> {
                val p = v.substringAfter("(").substringBefore(")").split(",").map { it.trim() }
                Color.argb((p[3].toFloat() * 255).toInt(), p[0].toInt(), p[1].toInt(), p[2].toInt())
            }
            v.length == 4 && v.startsWith("#") -> Color.parseColor("#" + v.drop(1).map { "$it$it" }.joinToString(""))
            else -> Color.parseColor(v)
        }
    } catch (e: Exception) { fallback }

    /** Intro, recap and credits from TheIntroDB: skip automatically or show a button, per your settings. */
    private val ticker = object : Runnable {
        override fun run() {
            if (!finished && ::player.isInitialized && player.duration > 0) {
                val pos = player.currentPosition
                val dur = player.duration
                val seg = segs.firstOrNull { s ->
                    s.kind != "preview" && s !in skipped && pos >= s.start && pos < (if (s.end < 0) dur else s.end) - 1500
                }
                if (seg != null && seg != activeSeg) {
                    activeSeg = seg
                    if (autoSkip.optBoolean(seg.kind)) { doSkip(seg); toastText(label(seg) + " skipped") }
                    else {
                        skipBtn.text = label(seg)
                        skipBtn.visibility = View.VISIBLE
                        skipBtn.requestFocus()
                    }
                } else if (seg == null && activeSeg != null) {
                    activeSeg = null
                    skipBtn.visibility = View.GONE
                }
            }
            ui.postDelayed(this, 500)
        }
    }

    private fun label(s: Seg) = when (s.kind) { "recap" -> "Skip recap"; "credits" -> if (hasNext) "Next episode" else "Skip credits"; else -> "Skip intro" }

    private fun doSkip(s: Seg) {
        skipped += s
        skipBtn.visibility = View.GONE
        if (s.kind == "credits" && hasNext) { nextRequested = true; ended = true; finishWithResult(null); return }
        if (s.end < 0) { ended = true; finishWithResult(null) } else player.seekTo(s.end)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // When "Skip intro" is on screen, OK skips instead of pausing.
        if (skipBtn.visibility == View.VISIBLE && event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) && !view.isControllerFullyVisible) {
            skipBtn.performClick(); return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun toastText(t: String) {
        if (t.isEmpty()) return
        info.text = t
        info.visibility = View.VISIBLE
        ui.postDelayed({ info.visibility = View.GONE }, 3500)
    }

    private fun pill(label: String) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTextColor(Color.BLACK)
        setBackgroundColor(0xFFF3EFE7.toInt())
        setPadding(dp(24), dp(12), dp(24), dp(12))
        isFocusable = true
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun finishWithResult(error: String?) {
        if (finished) return
        finished = true
        val out = JSONObject()
            .put("positionMs", if (ended) player.duration else player.currentPosition)
            .put("durationMs", maxOf(0L, player.duration))
            .put("videoId", cfg.optString("videoId"))
            .put("ended", ended)
        if (nextRequested) out.put("next", true)
        if (error != null) out.put("error", error).put("url", cfg.optString("url"))
        setResult(Activity.RESULT_OK, Intent().putExtra("result", out.toString()))
        finish()
    }

    override fun onStop() {
        super.onStop()
        if (!finished && ::player.isInitialized) player.pause()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }
}

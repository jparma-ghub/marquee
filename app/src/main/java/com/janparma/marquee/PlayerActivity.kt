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
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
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
    // Decoders that failed on this file; the next attempt skips them (hardware first, then software).
    private val badDecoders = HashSet<String>()
    private var attempts = 0
    private var resumeAt = -1L
    private var videoMime: String? = null
    private var firstFrame = false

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
        // Some TV chips (MediaTek, used in many Hisense TVs) crash in MediaCodec's asynchronous mode, so use the
        // classic synchronous mode. Decoders that already failed on this file are skipped.
        val selector = MediaCodecSelector { mime, secure, tunneling ->
            MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).filter { it.name !in badDecoders }
        }
        val renderers = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(selector)
            .forceDisableMediaCodecAsynchronousQueueing()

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
                handleError(error)
            }
            override fun onRenderedFirstFrame() { firstFrame = true }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) { ended = true; nextRequested = hasNext && autoSkip.optBoolean("credits"); finishWithResult(null) }
            }
        })

        player.setMediaItem(item, if (resumeAt >= 0) resumeAt else cfg.optLong("startMs", 0L))
        player.prepare()
        player.playWhenReady = true
        if (attempts == 0) toastText(cfg.optString("title"))
        // Sound but no picture after 10 seconds means the TV's decoder silently failed: switch to VLC (as Stremio does).
        ui.postDelayed({
            if (!finished && !firstFrame && player.videoFormat != null && player.isPlaying) {
                openVlcEngine(player.currentPosition)
            }
        }, 10_000)
    }

    private fun failedDecoder(error: Throwable): String? {
        var c: Throwable? = error
        while (c != null) {
            when (c) {
                is MediaCodecDecoderException -> c.codecInfo?.name?.let { return it }
                is MediaCodecRenderer.DecoderInitializationException -> c.codecInfo?.name?.let { return it }
            }
            c = c.cause
        }
        return null
    }

    private fun videoDecodersLeft(): List<MediaCodecInfo> {
        val mime = videoMime ?: player.videoFormat?.sampleMimeType ?: return emptyList()
        return try { MediaCodecSelector.DEFAULT.getDecoderInfos(mime, false, false).filter { it.name !in badDecoders } } catch (e: Exception) { emptyList() }
    }

    /** A decoder failed: try the next decoder on this TV, then an installed player app, then give up with a clear message. */
    private fun handleError(error: PlaybackException) {
        val decoding = error.errorCode in listOf(
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        )
        if (!decoding) { finishWithResult(friendly(error)); return }
        // Like Stremio on Android TV: when the TV's decoder refuses the file, switch to the VLC engine,
        // which can decode it in software. Same skips and progress; you keep your place.
        val pos = player.currentPosition
        openVlcEngine(if (pos > 0) pos else cfg.optLong("startMs", 0L))
    }

    private val vlcLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { res ->
        val json = res.data?.getStringExtra("result")
        val err = json?.let { JSONObject(it).optString("error") }.orEmpty()
        // If even VLC couldn't play it, try an installed player app before giving up.
        if (err.isNotEmpty() && openExternal(cfg.optLong("startMs", 0L))) return@registerForActivityResult
        finished = true
        setResult(Activity.RESULT_OK, Intent().putExtra("result", json ?: JSONObject().put("positionMs", 0).put("durationMs", 0).put("ended", false).toString()))
        finish()
    }

    private fun openVlcEngine(posMs: Long) {
        finished = true
        try { player.release() } catch (e: Exception) {}
        val next = JSONObject(cfg.toString()).put("startMs", posMs)
        vlcLauncher.launch(Intent(this, VlcPlayerActivity::class.java).putExtra("cfg", next.toString()))
    }

    private fun friendly(e: PlaybackException): String = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "LINK_DEAD: This link has expired or was removed. Pick another stream."
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "NETWORK: Couldn't reach the stream. Check the TV's internet connection."
        else -> "${e.errorCodeName}: ${e.message ?: ""}"
    }

    // ---- Backup players: VLC (can decode in software), then Just Player. Both report where you stopped. ----
    private var externalStartMs = 0L
    private val externalLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { res ->
        val x = res.data
        val pos = (x?.getIntExtra("position", -1)?.takeIf { it >= 0 }?.toLong())
            ?: x?.getLongExtra("extra_position", -1L)?.takeIf { it >= 0 } ?: externalStartMs
        val dur = (x?.getIntExtra("duration", -1)?.takeIf { it > 0 }?.toLong())
            ?: x?.getLongExtra("extra_duration", -1L)?.takeIf { it > 0 } ?: 0L
        val completed = x?.getStringExtra("end_by") == "playback_completion" || (dur > 0 && pos >= dur - 60_000)
        finished = true
        val out = JSONObject().put("positionMs", pos).put("durationMs", dur).put("videoId", cfg.optString("videoId")).put("ended", completed)
        setResult(Activity.RESULT_OK, Intent().putExtra("result", out.toString()))
        finish()
    }

    private fun installed(pkg: String) = try { packageManager.getPackageInfo(pkg, 0); true } catch (e: Exception) { false }

    private fun openExternal(posMs: Long): Boolean {
        val uri = Uri.parse(cfg.optString("url"))
        val title = cfg.optString("title")
        val intent = when {
            installed("org.videolan.vlc") -> Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*").setPackage("org.videolan.vlc")
                .setClassName("org.videolan.vlc", "org.videolan.vlc.gui.video.VideoPlayerActivity")
                .putExtra("title", title).putExtra("position", posMs).putExtra("from_start", false)
            installed("com.brouken.player") -> Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*").setPackage("com.brouken.player")
                .putExtra("title", title).putExtra("position", posMs.toInt()).putExtra("return_result", true)
            else -> return false
        }
        return try {
            finished = true
            externalStartMs = posMs
            if (::player.isInitialized) player.release()
            toastText("Opening in your backup player…")
            externalLauncher.launch(intent)
            true
        } catch (e: Exception) { false }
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

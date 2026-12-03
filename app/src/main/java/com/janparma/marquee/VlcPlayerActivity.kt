package com.janparma.marquee

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import org.json.JSONObject
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

/**
 * Backup player built on VLC's engine (libVLC), the same backup Stremio's Android TV app uses.
 * When the TV's own decoder refuses a file (common with 10-bit HEVC on MediaTek chips), VLC decodes it
 * in software. Same skips, progress reporting and subtitles as the main player.
 *
 * Remote: OK = play/pause, Left/Right = back/forward 10 s (hold to go faster),
 * Up or Menu = audio and subtitle choices, Back = stop.
 */
class VlcPlayerActivity : ComponentActivity() {

    private lateinit var libVlc: LibVLC
    private lateinit var player: MediaPlayer
    private lateinit var layout: VLCVideoLayout
    private lateinit var cfg: JSONObject
    private lateinit var overlay: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var timeView: TextView
    private lateinit var bar: ProgressBar
    private lateinit var skipBtn: Button
    private lateinit var toast: TextView
    private val ui = Handler(Looper.getMainLooper())

    private data class Seg(val kind: String, val start: Long, val end: Long)
    private var segs = listOf<Seg>()
    private var autoSkip = JSONObject()
    private var hasNext = false
    private val skipped = HashSet<Seg>()
    private var activeSeg: Seg? = null
    private var finished = false
    private var ended = false
    private var nextRequested = false
    private var seekRepeat = 0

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
        layout = VLCVideoLayout(this)
        root.addView(layout, FrameLayout.LayoutParams(-1, -1))

        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xCC000000.toInt())
            setPadding(dp(40), dp(20), dp(40), dp(24))
            visibility = View.GONE
        }
        titleView = text(20f).also { overlay.addView(it) }
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        overlay.addView(bar, LinearLayout.LayoutParams(-1, dp(10)).apply { topMargin = dp(12) })
        timeView = text(16f).also { overlay.addView(it) }
        overlay.addView(text(13f).apply { text = "OK play/pause  ·  ◀ ▶ skip 10 s  ·  ▲ audio & subtitles"; alpha = 0.7f })
        root.addView(overlay, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        skipBtn = Button(this).apply {
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(Color.BLACK)
            setBackgroundColor(0xFFF3EFE7.toInt())
            setPadding(dp(24), dp(12), dp(24), dp(12))
            visibility = View.GONE
            setOnClickListener { activeSeg?.let { doSkip(it) } }
        }
        root.addView(skipBtn, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(48), dp(150)) })

        toast = text(16f).apply { setBackgroundColor(0xAA000000.toInt()); setPadding(dp(16), dp(10), dp(16), dp(10)); visibility = View.GONE }
        root.addView(toast, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(48), dp(36), 0, 0) })
        setContentView(root)

        libVlc = LibVLC(this, arrayListOf("--network-caching=4000", "--http-reconnect", "--audio-time-stretch", "--sub-text-scale=90"))
        player = MediaPlayer(libVlc)
        player.attachViews(layout, null, true, false)

        val media = Media(libVlc, Uri.parse(cfg.optString("url")))
        // Hardware first, software when the TV's decoder refuses the file.
        media.setHWDecoderEnabled(true, false)
        media.addOption(":http-user-agent=Marquee/1.0 (Android TV)")
        val start = cfg.optLong("startMs", 0L)
        if (start > 0) media.addOption(":start-time=${start / 1000.0}")
        player.media = media
        media.release()

        cfg.optJSONArray("subs")?.let { arr ->
            for (i in 0 until arr.length()) {
                val u = arr.optJSONObject(i)?.optString("url").orEmpty()
                if (u.isNotEmpty()) try { player.addSlave(org.videolan.libvlc.interfaces.IMedia.Slave.Type.Subtitle, Uri.parse(u), false) } catch (e: Exception) {}
            }
        }

        player.setEventListener { ev ->
            when (ev.type) {
                MediaPlayer.Event.EndReached -> ui.post { ended = true; nextRequested = hasNext && autoSkip.optBoolean("credits"); finishWithResult(null) }
                MediaPlayer.Event.EncounteredError -> ui.post { finishWithResult("NO_DECODER: Neither of Marquee's players could play this file. Pick another copy, ideally one that says x264 or AVC.") }
            }
        }
        player.play()
        showToast(cfg.optString("title").ifEmpty { "Playing" } + "  ·  VLC engine")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (overlay.visibility == View.VISIBLE && player.isPlaying) overlay.visibility = View.GONE else finishWithResult(null)
            }
        })
        ui.post(ticker)
    }

    private val hideOverlay = Runnable { if (player.isPlaying) overlay.visibility = View.GONE }

    private fun showOverlay() {
        titleView.text = cfg.optString("title")
        updateOverlay()
        overlay.visibility = View.VISIBLE
        ui.removeCallbacks(hideOverlay)
        ui.postDelayed(hideOverlay, 4000)
    }

    private fun updateOverlay() {
        val t = player.time; val l = player.length
        bar.progress = if (l > 0) (t * 1000 / l).toInt() else 0
        timeView.text = "${fmt(t)} / ${fmt(l)}" + if (!player.isPlaying) "   ·   Paused" else ""
    }

    private fun fmt(ms: Long): String {
        if (ms <= 0) return "0:00"
        val s = ms / 1000; val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!finished && player.length > 0) {
                val pos = player.time; val dur = player.length
                if (overlay.visibility == View.VISIBLE) updateOverlay()
                val seg = segs.firstOrNull { s -> s.kind != "preview" && s !in skipped && pos >= s.start && pos < (if (s.end < 0) dur else s.end) - 1500 }
                if (seg != null && seg != activeSeg) {
                    activeSeg = seg
                    if (autoSkip.optBoolean(seg.kind)) { doSkip(seg); showToast(label(seg) + " skipped") }
                    else { skipBtn.text = label(seg); skipBtn.visibility = View.VISIBLE; skipBtn.requestFocus() }
                } else if (seg == null && activeSeg != null) {
                    activeSeg = null; skipBtn.visibility = View.GONE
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
        if (s.end < 0) { ended = true; finishWithResult(null) } else player.time = s.end
    }

    private fun chooseTracks() {
        val audio = player.audioTracks ?: emptyArray()
        val subs = player.spuTracks ?: emptyArray()
        val labels = audio.map { "Audio: ${it.name}" + if (it.id == player.audioTrack) "  ✓" else "" } +
            subs.map { "Subtitles: ${it.name}" + if (it.id == player.spuTrack) "  ✓" else "" }
        if (labels.isEmpty()) { showToast("No other audio or subtitle tracks"); return }
        AlertDialog.Builder(this)
            .setTitle("Audio and subtitles")
            .setItems(labels.toTypedArray()) { _, i ->
                if (i < audio.size) player.setAudioTrack(audio[i].id) else player.setSpuTrack(subs[i - audio.size].id)
            }
            .show()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (skipBtn.visibility == View.VISIBLE && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)) {
            skipBtn.performClick(); return true
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> {
                if (player.isPlaying) player.pause() else player.play(); showOverlay(); return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { player.play(); showOverlay(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { player.pause(); showOverlay(); return true }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                seekRepeat = if (event.repeatCount > 0) seekRepeat + 1 else 0
                val step = if (seekRepeat > 10) 60_000L else if (seekRepeat > 3) 30_000L else 10_000L
                val back = keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_MEDIA_REWIND
                val target = (player.time + if (back) -step else step).coerceIn(0L, maxOf(0L, player.length - 2000))
                player.time = target
                showOverlay(); return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MENU -> { chooseTracks(); return true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_INFO -> { showOverlay(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    // Phone: tap the left third to go back 10 s, the right third to go forward 10 s, the middle to play/pause.
    // Long-press anywhere for audio and subtitles.
    private var downAt = 0L
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> downAt = event.eventTime
            MotionEvent.ACTION_UP -> {
                if (event.eventTime - downAt > 600) { chooseTracks(); return true }
                val w = resources.displayMetrics.widthPixels
                when {
                    event.x < w / 3f -> player.time = maxOf(0L, player.time - 10_000)
                    event.x > w * 2 / 3f -> player.time = minOf(maxOf(0L, player.length - 2000), player.time + 10_000)
                    else -> if (player.isPlaying) player.pause() else player.play()
                }
                showOverlay()
            }
        }
        return true
    }

    private fun text(sp: Float) = TextView(this).apply { setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp) }

    private fun showToast(t: String) {
        toast.text = t; toast.visibility = View.VISIBLE
        ui.postDelayed({ toast.visibility = View.GONE }, 3500)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun finishWithResult(error: String?) {
        if (finished) return
        finished = true
        val len = maxOf(0L, player.length)
        val out = JSONObject()
            .put("positionMs", if (ended) len else player.time)
            .put("durationMs", len)
            .put("videoId", cfg.optString("videoId"))
            .put("ended", ended)
        if (nextRequested) out.put("next", true)
        if (error != null) out.put("error", error)
        setResult(Activity.RESULT_OK, Intent().putExtra("result", out.toString()))
        finish()
    }

    override fun onStop() {
        super.onStop()
        if (!finished) player.pause()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        try { player.stop(); player.detachViews(); player.release(); libVlc.release() } catch (e: Exception) {}
        super.onDestroy()
    }
}

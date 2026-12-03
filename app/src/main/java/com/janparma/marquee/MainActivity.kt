package com.janparma.marquee

import android.annotation.SuppressLint
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONObject

/**
 * Marquee for Android TV: the Marquee website (the Stremio reskin with all the Marquee extras) in a
 * full-screen WebView, driven with the remote. Videos open in PlayerActivity, the built-in player
 * that handles 4K HEVC, MKV and DTS, and skips intros and recaps.
 */
class MainActivity : ComponentActivity() {

    companion object {
        const val HOME = "https://jparma-ghub.github.io/marquee/app/"
    }

    private lateinit var web: WebView
    private var lastBack = 0L
    private val tv by lazy {
        (getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }

    private val playerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val json = res.data?.getStringExtra("result") ?: JSONObject().put("positionMs", 0).put("durationMs", 0).put("ended", false).toString()
        web.evaluateJavascript("window.__marqueeTvResult && window.__marqueeTvResult(${JSONObject.quote(json)})", null)
    }

    /** Called from the website (window.MarqueeTV). */
    inner class Bridge {
        @JavascriptInterface
        fun play(cfg: String) {
            runOnUiThread {
                playerLauncher.launch(Intent(this@MainActivity, PlayerActivity::class.java).putExtra("cfg", cfg))
            }
        }

        @JavascriptInterface
        fun version(): String = BuildConfig.VERSION_NAME

        /** "Play in: Stremio app": open the official Stremio app at a title's stream list. */
        @JavascriptInterface
        fun openStremio(link: String): Boolean {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try {
                if (intent.resolveActivity(packageManager) == null) return false
                runOnUiThread { startActivity(intent) }
                true
            } catch (e: Exception) { false }
        }

        /** TV or phone: the website adjusts its layout and remote navigation for TVs only. */
        @JavascriptInterface
        fun isTv(): Boolean = tv

        @JavascriptInterface
        fun checkForUpdate() { runOnUiThread { Updater.check(this@MainActivity, manual = true) } }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (tv) hideSystemBars()

        web = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0a0a0c"))
            isFocusable = true
            isFocusableInTouchMode = true
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                useWideViewPort = true
                loadWithOverviewMode = true
                cacheMode = WebSettings.LOAD_DEFAULT
                userAgentString = "$userAgentString MarqueeTV/${BuildConfig.VERSION_NAME}"
            }
            addJavascriptInterface(Bridge(), "MarqueeTV")
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                    val url = req.url.toString()
                    // Stay inside Marquee; outside links (IMDb, Wikipedia...) open in another app if there is one.
                    if (url.startsWith("https://jparma-ghub.github.io/marquee/")) return false
                    return try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))); true } catch (e: Exception) { true }
                }

                override fun onReceivedError(view: WebView, req: WebResourceRequest, err: WebResourceError) {
                    if (req.isForMainFrame) {
                        view.loadData(OFFLINE_PAGE, "text/html", "utf-8")
                    }
                }
            }
        }
        // Keep the page's renderer at top priority so button presses are handled right away.
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        web.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        setContentView(web, ViewGroup.LayoutParams(-1, -1))
        if (savedInstanceState != null) web.restoreState(savedInstanceState) else web.loadUrl(HOME)
        web.requestFocus()
        web.postDelayed({ Updater.check(this) }, 6000)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })
    }

    /** Back closes pop-ups and menus first, then goes back a page, and only exits from Home (press twice). */
    private fun goBack() {
        web.evaluateJavascript(BACK_JS) { r ->
            if (r?.contains("exit") == true) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastBack < 2000) finish()
                else { lastBack = now; Toast.makeText(this, "Press Back again to exit Marquee", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Remote "menu" key opens search, like Stremio.
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_SEARCH) {
            web.evaluateJavascript("location.hash = '#/search'", null); return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun hideSystemBars() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && tv) hideSystemBars()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onResume() { super.onResume(); web.onResume() }
    override fun onPause() { web.onPause(); super.onPause() }
    override fun onDestroy() { web.destroy(); super.onDestroy() }
}

private const val BACK_JS = """
(function () {
  var open = document.querySelector('[class*="overlay-"], [class*="modal-dialog"], [class*="menu-layer"], [class*="popup-menu"], [class*="dropdown"][class*="open"]');
  if (open) {
    ['keydown', 'keyup'].forEach(function (t) {
      var e = new KeyboardEvent(t, { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true });
      (document.activeElement || document.body).dispatchEvent(e);
    });
    return 'handled';
  }
  var h = location.hash || '';
  if (h === '' || h === '#' || h === '#/' || h === '#/board') return 'exit';
  history.back();
  return 'handled';
})();
"""

private const val OFFLINE_PAGE = """
<html><body style="background:#0a0a0c;color:#f3efe7;font-family:sans-serif;display:flex;align-items:center;justify-content:center;height:100vh;margin:0">
<div style="text-align:center">
<div style="font-size:42px;font-weight:800;color:#e5383b">Marquee</div>
<p style="font-size:22px">Can't reach the internet right now.</p>
<button autofocus onclick="location.href='https://jparma-ghub.github.io/marquee/app/'" style="font-size:22px;padding:14px 32px;border-radius:40px;border:0;background:#e5383b;color:#fff">Try again</button>
</div></body></html>
"""

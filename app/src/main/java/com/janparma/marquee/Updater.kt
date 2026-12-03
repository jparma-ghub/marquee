package com.janparma.marquee

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks the Marquee website for a newer TV app when the app opens. If there is one it downloads it and
 * opens Android's install screen, so you never need Downloader again (Android asks you to confirm installs).
 */
object Updater {
    private const val INFO = "https://jparma-ghub.github.io/marquee/tv-version.json"
    private var checked = false

    fun check(activity: Activity, manual: Boolean = false) {
        if (checked && !manual) return
        checked = true
        Thread {
            try {
                val info = JSONObject(fetch("$INFO?t=${System.currentTimeMillis()}"))
                val latest = info.optInt("versionCode")
                if (latest <= BuildConfig.VERSION_CODE) {
                    if (manual) activity.runOnUiThread { Toast.makeText(activity, "Marquee is up to date", Toast.LENGTH_SHORT).show() }
                    return@Thread
                }
                val notes = info.optString("notes", "")
                activity.runOnUiThread {
                    if (activity.isFinishing) return@runOnUiThread
                    AlertDialog.Builder(activity)
                        .setTitle("Marquee update ready")
                        .setMessage("Version ${info.optString("versionName")} is available." + (if (notes.isNotEmpty()) "\n\n$notes" else "") + "\n\nIt takes about a minute.")
                        .setPositiveButton("Update now") { _, _ -> download(activity, info.optString("url")) }
                        .setNegativeButton("Later", null)
                        .show()
                }
            } catch (e: Exception) {
                if (manual) activity.runOnUiThread { Toast.makeText(activity, "Couldn't check for updates", Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }

    private fun fetch(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 15000; c.useCaches = false
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    private fun download(activity: Activity, url: String) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(activity, "Allow Marquee to install updates, then press Back and choose Update again", Toast.LENGTH_LONG).show()
            checked = false
            try {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            } catch (e: Exception) {
                activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
            }
            return
        }
        Toast.makeText(activity, "Downloading the update…", Toast.LENGTH_LONG).show()
        Thread {
            try {
                val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
                val file = File(dir, "Marquee-TV.apk")
                val c = URL("$url?t=${System.currentTimeMillis()}").openConnection() as HttpURLConnection
                c.connectTimeout = 15000; c.readTimeout = 60000; c.useCaches = false
                c.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.updates", file)
                activity.runOnUiThread {
                    activity.startActivity(Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            } catch (e: Exception) {
                activity.runOnUiThread { Toast.makeText(activity, "Update download failed. Try again later.", Toast.LENGTH_LONG).show() }
                checked = false
            }
        }.start()
    }
}

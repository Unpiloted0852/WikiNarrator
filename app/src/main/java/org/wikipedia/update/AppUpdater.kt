package org.wikipedia.update

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.wikipedia.BuildConfig
import org.wikipedia.R
import org.wikipedia.util.log.L
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Updates from GitHub Releases: compares the latest release tag (vX.Y.Z) with this build and, when
 * it's newer, offers to download the attached APK and hand it to Android's package installer.
 * Builds without a release repository (every flavor but WikiNarrator) never check.
 */
object AppUpdater {
    private const val PREFS_NAME = "app_updater"
    private const val PREF_LAST_CHECK = "last_check"
    private const val PREF_SKIPPED = "skipped_version"
    private const val CHECK_INTERVAL_MILLIS = 6 * 60 * 60 * 1000L
    private const val DOWNLOAD_ATTEMPTS = 3

    val isEnabled get() = BuildConfig.UPDATE_REPO.isNotEmpty()

    private class Release(val version: String, val notes: String, val apkUrl: String, val apkSize: Long)

    /** Runs when the app opens, at most every few hours, and says nothing unless there's an update. */
    fun checkInBackground(activity: Activity, scope: LifecycleCoroutineScope) {
        if (!isEnabled) return
        val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong(PREF_LAST_CHECK, 0) < CHECK_INTERVAL_MILLIS) return
        prefs.edit { putLong(PREF_LAST_CHECK, System.currentTimeMillis()) }
        scope.launch {
            val release = withContext(Dispatchers.IO) { fetchLatest() } ?: return@launch
            if (isNewer(release.version, BuildConfig.VERSION_NAME) && prefs.getString(PREF_SKIPPED, null) != release.version && !activity.isFinishing) {
                offer(activity, release, allowSkip = true)
            }
        }
    }

    /** The "Check for updates" setting, which always reports what it found. */
    fun checkNow(activity: Activity, scope: LifecycleCoroutineScope) {
        if (!isEnabled) return
        Toast.makeText(activity, R.string.app_update_checking, Toast.LENGTH_SHORT).show()
        scope.launch {
            val release = withContext(Dispatchers.IO) { fetchLatest() }
            if (activity.isFinishing) return@launch
            when {
                release == null -> Toast.makeText(activity, R.string.app_update_unreachable, Toast.LENGTH_LONG).show()
                !isNewer(release.version, BuildConfig.VERSION_NAME) ->
                    Toast.makeText(activity, activity.getString(R.string.app_update_current, BuildConfig.VERSION_NAME), Toast.LENGTH_LONG).show()
                else -> offer(activity, release, allowSkip = false)
            }
        }
    }

    private fun offer(activity: Activity, release: Release, allowSkip: Boolean) {
        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.app_update_available, release.version))
            .setMessage(activity.getString(R.string.app_update_message, BuildConfig.VERSION_NAME, release.notes.take(1500)))
            .setPositiveButton(R.string.app_update_install) { _, _ -> install(activity, release) }
            .setNegativeButton(R.string.app_update_later, null)
        if (allowSkip) {
            builder.setNeutralButton(R.string.app_update_skip) { _, _ ->
                activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit { putString(PREF_SKIPPED, release.version) }
            }
        }
        builder.show()
    }

    private fun install(activity: Activity, release: Release) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(activity, R.string.app_update_allow_installs, Toast.LENGTH_LONG).show()
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${activity.packageName}".toUri()))
            return
        }
        Toast.makeText(activity, activity.getString(R.string.app_update_downloading, release.version), Toast.LENGTH_SHORT).show()
        val context = activity.applicationContext
        Thread {
            val error = downloadAndInstall(context, release)
            if (error != null) {
                activity.runOnUiThread {
                    Toast.makeText(context, context.getString(R.string.app_update_failed, error), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** Streams the APK straight into an install session; returns what went wrong, if anything. */
    private fun downloadAndInstall(context: Context, release: Release): String? {
        val installer = context.packageManager.packageInstaller
        var lastError: Exception? = null
        // A download can drop on a weak connection, so it gets a few tries.
        repeat(DOWNLOAD_ATTEMPTS) { attempt ->
            var sessionId = -1
            try {
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(context.packageName)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
                sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    val connection = URL(release.apkUrl).openConnection() as HttpURLConnection
                    connection.instanceFollowRedirects = true
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 30_000
                    try {
                        if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("server answered ${connection.responseCode}")
                        val received = connection.inputStream.use { input ->
                            session.openWrite("update.apk", 0, if (release.apkSize > 0) release.apkSize else -1).use { output ->
                                input.copyTo(output, 64 * 1024).also { session.fsync(output) }
                            }
                        }
                        if (release.apkSize > 0 && received < release.apkSize) throw IOException("download incomplete")
                    } finally {
                        connection.disconnect()
                    }
                    val status = PendingIntent.getBroadcast(context, sessionId, Intent(context, InstallReceiver::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                    session.commit(status.intentSender)
                }
                return null
            } catch (e: Exception) {
                lastError = e
                L.w("Update attempt ${attempt + 1} failed", e)
                if (sessionId >= 0) runCatching { installer.abandonSession(sessionId) }
                Thread.sleep(2000L * (attempt + 1))
            }
        }
        return lastError?.message ?: "unknown error"
    }

    /** Receives the installer's result, and shows Android's confirmation screen when it asks for one. */
    class InstallReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                PackageInstaller.STATUS_SUCCESS -> {}
                else -> {
                    val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown error"
                    L.w("Update not installed: $message")
                    Toast.makeText(context, context.getString(R.string.app_update_failed, message), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun fetchLatest(): Release? = try {
        val connection = URL("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest").openConnection() as HttpURLConnection
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        if (connection.responseCode != HttpURLConnection.HTTP_OK) null else {
            val json = JSONObject(connection.inputStream.bufferedReader().readText())
            val assets = json.getJSONArray("assets")
            (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.getString("name").endsWith(".apk") }
                ?.let { Release(json.getString("tag_name").removePrefix("v"), json.optString("body"), it.getString("browser_download_url"), it.optLong("size")) }
        }
    } catch (e: Exception) {
        L.w("Update check failed", e)
        null
    }

    /** Compares dotted versions numerically, so 1.10.0 is newer than 1.9.3. */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = candidate.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}

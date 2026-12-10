package org.wikipedia.update

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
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
import java.util.concurrent.TimeUnit

/**
 * Updates from GitHub Releases: compares the latest release tag (vX.Y.Z) with this build and, when
 * it's newer, offers to download the attached APK and hand it to Android's package installer.
 * Builds without a release repository (every flavor but WikiNarrator) never check.
 *
 * With automatic updates on (the default), [AppUpdateWorker] also checks about twice a day in the
 * background and installs a new version by itself on Wi-Fi, never while narration is playing.
 */
object AppUpdater {
    private const val PREFS_NAME = "app_updater"
    private const val PREF_LAST_CHECK = "last_check"
    private const val PREF_SKIPPED = "skipped_version"
    private const val CHECK_INTERVAL_MILLIS = 6 * 60 * 60 * 1000L
    private const val PREF_AUTO_INSTALL = "auto_install"
    private const val DOWNLOAD_ATTEMPTS = 3
    private const val WORK_NAME = "app_auto_update"
    private const val WORK_INTERVAL_HOURS = 12L
    private const val CHANNEL_ID = "app_updates"
    private const val NOTIFICATION_ID = 7301
    private const val EXTRA_BACKGROUND = "background"
    private const val EXTRA_VERSION = "version"

    val isEnabled get() = BuildConfig.UPDATE_REPO.isNotEmpty()

    internal class Release(val version: String, val notes: String, val apkUrl: String, val apkSize: Long)

    /** Runs when the app opens, at most every few hours, and says nothing unless there's an update. */
    fun checkInBackground(activity: Activity, scope: LifecycleCoroutineScope) {
        if (!isEnabled) return
        scheduleAutoUpdates(activity)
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

    fun isAutoInstallEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(PREF_AUTO_INSTALL, true)

    /** The "Install updates automatically" setting. Turning it on asks for permission to install, if needed. */
    fun setAutoInstallEnabled(activity: Activity, enabled: Boolean) {
        activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit { putBoolean(PREF_AUTO_INSTALL, enabled) }
        scheduleAutoUpdates(activity)
        if (enabled && !activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(activity, R.string.app_update_allow_auto_installs, Toast.LENGTH_LONG).show()
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${activity.packageName}".toUri()))
        }
    }

    /** Starts or stops the periodic background check to match the setting. Safe to call often. */
    fun scheduleAutoUpdates(context: Context) {
        if (!isEnabled) return
        val workManager = WorkManager.getInstance(context.applicationContext)
        if (!isAutoInstallEnabled(context)) {
            workManager.cancelUniqueWork(WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<AppUpdateWorker>(WORK_INTERVAL_HOURS, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** What the background worker should do about [release]. */
    internal fun shouldAutoInstall(context: Context, release: Release): Boolean =
        isAutoInstallEnabled(context) &&
            isNewer(release.version, BuildConfig.VERSION_NAME) &&
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(PREF_SKIPPED, null) != release.version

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
    internal fun downloadAndInstall(context: Context, release: Release, background: Boolean = false): String? {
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
                    val result = Intent(context, InstallReceiver::class.java)
                        .putExtra(EXTRA_BACKGROUND, background)
                        .putExtra(EXTRA_VERSION, release.version)
                    val status = PendingIntent.getBroadcast(context, sessionId, result,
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

    /**
     * Receives the installer's result. When Android wants a tap to confirm, it shows the confirmation
     * screen straight away for an update started from the app, and a notification for a background one,
     * since apps in the background can't open screens.
     */
    class InstallReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val background = intent.getBooleanExtra(EXTRA_BACKGROUND, false)
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                    if (background) {
                        notifyConfirmNeeded(context, confirm, intent.getStringExtra(EXTRA_VERSION).orEmpty())
                    } else {
                        context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                PackageInstaller.STATUS_SUCCESS -> {}
                else -> {
                    val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown error"
                    L.w("Update not installed: $message")
                    if (!background) {
                        Toast.makeText(context, context.getString(R.string.app_update_failed, message), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        private fun notifyConfirmNeeded(context: Context, confirm: Intent, version: String) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                // Without notifications the in-app prompt offers the update next time the app opens.
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, context.getString(R.string.app_update_channel_name), NotificationManager.IMPORTANCE_DEFAULT))
            }
            val tap = PendingIntent.getActivity(context, NOTIFICATION_ID, confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_download_24px)
                .setContentTitle(context.getString(R.string.app_update_ready_title, version))
                .setContentText(context.getString(R.string.app_update_ready_text))
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }
    }

    internal fun fetchLatest(): Release? = try {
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

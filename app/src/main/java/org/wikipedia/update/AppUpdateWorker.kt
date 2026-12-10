package org.wikipedia.update

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.wikipedia.narration.NarrationPlayer
import org.wikipedia.narration.NarrationStatus

/**
 * The background half of automatic updates. WorkManager runs it about twice a day on Wi-Fi with the
 * battery not low. It installs a newer release by itself, but waits while narration is playing,
 * because an update restarts the app.
 */
class AppUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!AppUpdater.isEnabled || !AppUpdater.isAutoInstallEnabled(context)) return Result.success()
        if (!context.packageManager.canRequestPackageInstalls()) {
            // Without permission to install, the prompt in the app is the way to update.
            return Result.success()
        }
        val release = withContext(Dispatchers.IO) { AppUpdater.fetchLatest() } ?: return Result.retry()
        if (!AppUpdater.shouldAutoInstall(context, release)) return Result.success()
        if (NarrationPlayer.state.value.status != NarrationStatus.IDLE) return Result.retry()
        val error = withContext(Dispatchers.IO) { AppUpdater.downloadAndInstall(context, release, background = true) }
        return if (error == null) Result.success() else Result.retry()
    }
}

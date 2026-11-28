package org.wikipedia.narration

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import org.wikipedia.R
import org.wikipedia.page.PageActivity

/**
 * Keeps narration alive with the screen off and exposes it to the lock screen and headset buttons.
 * It deliberately never requests audio focus, so that it mixes with other audio instead of being paused by it.
 */
class NarrationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var mediaSession: MediaSession
    private lateinit var wakeLock: PowerManager.WakeLock

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            NarrationPlayer.pause()
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        mediaSession = MediaSession(this, "WikipediaNarration").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = NarrationPlayer.resume()
                override fun onPause() = NarrationPlayer.pause()
                override fun onStop() = NarrationPlayer.stop()
                override fun onSkipToNext() = NarrationPlayer.skipSection(1)
                override fun onSkipToPrevious() = NarrationPlayer.skipSection(-1)
            })
            isActive = true
        }
        startInForeground(buildNotification(NarrationPlayer.state.value))
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wikipedia:narration")
            .apply { acquire() }
        ContextCompat.registerReceiver(this, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)

        NarrationPlayer.state.onEach { state ->
            if (state.status == NarrationStatus.IDLE || state.status == NarrationStatus.ERROR) {
                stopSelf()
            } else {
                updateSession(state)
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(state))
            }
        }.launchIn(scope)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> NarrationPlayer.togglePause()
            ACTION_NEXT -> NarrationPlayer.skipSection(1)
            ACTION_PREVIOUS -> NarrationPlayer.skipSection(-1)
            ACTION_STOP -> NarrationPlayer.stop()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        unregisterReceiver(noisyReceiver)
        wakeLock.release()
        mediaSession.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startInForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateSession(state: NarrationState) {
        val playbackState = if (state.status == NarrationStatus.PAUSED) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING
        mediaSession.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .setState(playbackState, PlaybackState.PLAYBACK_POSITION_UNKNOWN, state.speed)
            .build())
    }

    private fun buildNotification(state: NarrationState): Notification {
        val isPaused = state.status == NarrationStatus.PAUSED
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_narration_play)
            .setContentTitle(state.articleTitle)
            .setContentText(state.sectionTitle)
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, PageActivity.newIntent(this), PendingIntent.FLAG_IMMUTABLE))
            .addAction(action(R.drawable.ic_narration_previous, R.string.narration_previous_section, ACTION_PREVIOUS))
            .addAction(action(if (isPaused) R.drawable.ic_narration_play else R.drawable.ic_narration_pause,
                if (isPaused) R.string.narration_play else R.string.narration_pause, ACTION_TOGGLE))
            .addAction(action(R.drawable.ic_narration_next, R.string.narration_next_section, ACTION_NEXT))
            .addAction(action(R.drawable.ic_narration_close, R.string.narration_stop, ACTION_STOP))
            .setStyle(Notification.MediaStyle().setMediaSession(mediaSession.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    private fun action(icon: Int, title: Int, actionName: String): Notification.Action {
        val intent = PendingIntent.getService(this, actionName.hashCode(),
            Intent(this, NarrationService::class.java).setAction(actionName), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Action.Builder(Icon.createWithResource(this, icon), getString(title), intent).build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.narration_channel_name), NotificationManager.IMPORTANCE_LOW))
        }
    }

    companion object {
        private const val CHANNEL_ID = "narration"
        private const val NOTIFICATION_ID = 7001
        private const val ACTION_TOGGLE = "org.wikipedia.narration.TOGGLE"
        private const val ACTION_NEXT = "org.wikipedia.narration.NEXT"
        private const val ACTION_PREVIOUS = "org.wikipedia.narration.PREVIOUS"
        private const val ACTION_STOP = "org.wikipedia.narration.STOP"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, NarrationService::class.java))
        }
    }
}

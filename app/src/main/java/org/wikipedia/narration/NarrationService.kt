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
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.wikipedia.R
import org.wikipedia.page.PageActivity

/**
 * Keeps narration alive with the screen off and exposes it to the lock screen, headset buttons and
 * Android Auto. On the phone it doesn't request audio focus, so that it mixes with other audio
 * instead of being paused by it. In the car it has to: Android Auto plays the phone's media through
 * the car only for the app holding audio focus, and the car stays silent otherwise.
 */
class NarrationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var mediaSession: MediaSession
    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var resumeOnFocusGain = false
    private var inCar = false
    private var carConnectedAtMillis = 0L
    private var reclaimFocusJob: Job? = null
    private var lastMetadataKey: Pair<String, String>? = null

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    NarrationPlayer.resume()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                resumeOnFocusGain = false
                if (System.currentTimeMillis() - carConnectedAtMillis < CAR_SETTLE_MILLIS && isNarrating()) {
                    // Android Auto takes focus for itself while it connects, which isn't a reason to stop.
                    reclaimFocusAfter(CAR_RECLAIM_DELAY_MILLIS)
                } else {
                    NarrationPlayer.pause()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // Speech is hard to follow under a navigation prompt or a call, so it pauses rather than ducks.
                if (isNarrating()) {
                    resumeOnFocusGain = true
                    NarrationPlayer.pause()
                }
            }
        }
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            NarrationPlayer.pause()
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        audioManager = getSystemService(AudioManager::class.java)
        mediaSession = MediaSession(this, "WikipediaNarration").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = NarrationPlayer.resume()
                override fun onPause() = NarrationPlayer.pause()
                override fun onStop() = NarrationPlayer.stop()
                override fun onSkipToNext() = NarrationPlayer.skipSection(1)
                override fun onSkipToPrevious() = NarrationPlayer.skipSection(-1)
                override fun onRewind() = NarrationPlayer.skipBy(-NarrationPlayer.SKIP_BACK_SECONDS)
                override fun onFastForward() = NarrationPlayer.skipBy(NarrationPlayer.SKIP_FORWARD_SECONDS)
                override fun onCustomAction(action: String, extras: Bundle?) {
                    when (action) {
                        CUSTOM_SKIP_BACK -> onRewind()
                        CUSTOM_SKIP_FORWARD -> onFastForward()
                    }
                }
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
                updateAudioFocus()
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(state))
            }
        }.launchIn(scope)

        AndroidAutoConnection.isProjecting(this).onEach { projecting ->
            if (projecting && !inCar) {
                carConnectedAtMillis = System.currentTimeMillis()
            }
            inCar = projecting
            if (projecting) {
                // Give Android Auto a moment to finish taking focus for itself as it connects.
                reclaimFocusAfter(CAR_RECLAIM_DELAY_MILLIS)
            } else {
                abandonAudioFocus()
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
        abandonAudioFocus()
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

    private fun isNarrating(): Boolean {
        return NarrationPlayer.state.value.status.let {
            it == NarrationStatus.PLAYING || it == NarrationStatus.BUFFERING || it == NarrationStatus.PREPARING
        }
    }

    private fun reclaimFocusAfter(delayMillis: Long) {
        reclaimFocusJob?.cancel()
        reclaimFocusJob = scope.launch {
            delay(delayMillis)
            updateAudioFocus()
        }
    }

    private fun updateAudioFocus() {
        if (!inCar) {
            abandonAudioFocus()
        } else if (!hasAudioFocus && isNarrating()) {
            requestAudioFocus()
        }
    }

    private fun requestAudioFocus() {
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
                .setAcceptsDelayedFocusGain(true)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(focusListener)
                .build()
                .also { focusRequest = it }
            audioManager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
        when (result) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> hasAudioFocus = true
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                // Something like a phone call has the car's audio; narration starts when it ends.
                resumeOnFocusGain = true
                NarrationPlayer.pause()
            }
        }
    }

    private fun abandonAudioFocus() {
        reclaimFocusJob?.cancel()
        resumeOnFocusGain = false
        if (!hasAudioFocus && focusRequest == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(focusListener)
        }
        hasAudioFocus = false
    }

    private fun updateSession(state: NarrationState) {
        val metadataKey = state.articleTitle to state.sectionTitle
        if (metadataKey != lastMetadataKey) {
            lastMetadataKey = metadataKey
            // Android Auto and the lock screen show what's being read from this.
            mediaSession.setMetadata(MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, state.articleTitle)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, state.articleTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, state.sectionTitle)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, state.sectionTitle)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, getString(R.string.app_name))
                .build())
        }
        val playbackState = if (state.status == NarrationStatus.PAUSED) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING
        mediaSession.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackState.ACTION_REWIND or PlaybackState.ACTION_FAST_FORWARD)
            // Android Auto and the system media controls show these as extra buttons.
            .addCustomAction(PlaybackState.CustomAction.Builder(CUSTOM_SKIP_BACK,
                getString(R.string.narration_skip_back, NarrationPlayer.SKIP_BACK_SECONDS), R.drawable.ic_narration_skip_back).build())
            .addCustomAction(PlaybackState.CustomAction.Builder(CUSTOM_SKIP_FORWARD,
                getString(R.string.narration_skip_forward, NarrationPlayer.SKIP_FORWARD_SECONDS), R.drawable.ic_narration_skip_forward).build())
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
        private const val CAR_SETTLE_MILLIS = 5000L
        private const val CAR_RECLAIM_DELAY_MILLIS = 1500L
        private const val ACTION_TOGGLE = "org.wikipedia.narration.TOGGLE"
        private const val ACTION_NEXT = "org.wikipedia.narration.NEXT"
        private const val ACTION_PREVIOUS = "org.wikipedia.narration.PREVIOUS"
        private const val ACTION_STOP = "org.wikipedia.narration.STOP"
        private const val CUSTOM_SKIP_BACK = "org.wikipedia.narration.SKIP_BACK"
        private const val CUSTOM_SKIP_FORWARD = "org.wikipedia.narration.SKIP_FORWARD"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, NarrationService::class.java))
        }
    }
}

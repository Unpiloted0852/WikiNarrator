package org.wikipedia.narration

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.PowerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.wikipedia.BuildConfig
import org.wikipedia.util.log.L
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher

enum class NarrationStatus { IDLE, PREPARING, PLAYING, BUFFERING, PAUSED, ERROR }

data class NarrationState(
    val status: NarrationStatus = NarrationStatus.IDLE,
    val articleKey: String? = null,
    val articleTitle: String = "",
    val sectionTitle: String = "",
    val speed: Float = 1f,
    val voice: NarrationVoiceType = NarrationVoiceType.OTIS
)

/** A running sleep timer: a countdown of listening time, or the end of the article being read. */
sealed interface SleepTimer {
    data class Countdown(val remainingMillis: Long) : SleepTimer
    data object EndOfArticle : SleepTimer
}

/** A word to mark on the page: its block, and its position among that block's words. */
data class NarrationCue(val blockId: Int, val wordIndex: Int)

/**
 * Synthesizes an article sentence by sentence with the chosen on-device voice and streams it to
 * an AudioTrack. A small queue of finished audio stays ahead of playback so that a slow sentence
 * doesn't interrupt the one being spoken.
 */
object NarrationPlayer {
    private const val PREFS_NAME = "narration"
    private const val PREF_VOICE = "voice"
    // The voice is only a little faster than speech on many phones, so it's let far ahead to cover slow moments.
    private const val AUDIO_QUEUE_SIZE = 10
    private const val HEAD_START_SECONDS = 3
    // How much of an open article is spoken before anyone presses play, and how long the voice is then kept loaded.
    private const val OPENING_SECONDS = 6
    private const val ENGINE_IDLE_MILLIS = 60_000L
    private const val CUE_POLL_MILLIS = 40L
    private const val WRITE_BLOCK_SAMPLES = 2048

    val SPEEDS = listOf(1f, 1.15f, 1.3f, 0.9f)
    const val SKIP_BACK_SECONDS = 10
    const val SKIP_FORWARD_SECONDS = 30
    val SLEEP_TIMER_MINUTES = listOf(15, 30, 45, 60)
    private const val SLEEP_FADE_MILLIS = 10_000L
    private const val SLEEP_TICK_MILLIS = 250L
    // How long a sentence nobody has synthesized yet is guessed to take at normal speed.
    private const val ESTIMATED_MILLIS_PER_CHAR = 65f

    private class SpokenChunk(val index: Int, val samples: FloatArray, val pauseMillis: Int, val wordEnds: IntArray)

    /** The start of an article that's open on screen, spoken ahead so that play is answered at once. */
    private class Opening(val articleKey: String, val title: String, val script: ArticleScript, val voice: NarrationVoiceType, val speed: Float) {
        val spoken = ConcurrentHashMap<Int, SpokenAudio>()
    }

    /** A clip already handed to the track, placed on the track's own timeline. */
    private class QueuedClip(val startFrame: Long, val endFrame: Long, val index: Int, val chunk: NarrationChunk, val wordEnds: IntArray)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // The native engine isn't thread safe, so all synthesis happens on one dedicated thread.
    private val synthesisDispatcher = Executors.newSingleThreadExecutor { Thread(it, "narration-synthesis") }.asCoroutineDispatcher()
    private val lifecycleLock = Mutex()

    private val _state = MutableStateFlow(NarrationState())
    val state = _state.asStateFlow()

    private val _cue = MutableStateFlow<NarrationCue?>(null)
    val cue = _cue.asStateFlow()

    // Only touched on the synthesis thread.
    private var engine: NarrationVoice? = null
    @Volatile private var opening: Opening? = null
    @Volatile private var openingJob: Job? = null
    @Volatile private var releaseJob: Job? = null
    private var startedAtNanos = 0L
    private var appContext: Context? = null
    private var script: ArticleScript? = null
    private var positionChunk = 0
    private var runJob: Job? = null

    @Volatile private var paused = false

    // The sentence being heard and how far into it, as opposed to positionChunk, which runs ahead with the buffer.
    @Volatile private var playingChunk = 0
    @Volatile private var playingIntoMillis = 0L
    // How long each sentence of the current script took to play, at the current speed.
    private val chunkMillis = ConcurrentHashMap<Int, Long>()

    private val _sleepTimer = MutableStateFlow<SleepTimer?>(null)
    val sleepTimer = _sleepTimer.asStateFlow()
    private var sleepJob: Job? = null
    @Volatile private var currentTrack: AudioTrack? = null
    @Volatile private var volume = 1f

    /** An article waiting to be read after the current one, with its HTML fetched only when its turn comes. */
    class QueuedArticle(val key: String, val title: String, val loadHtml: suspend () -> String)

    private val upNext = ArrayDeque<QueuedArticle>()

    /**
     * Speaks the first sentences of an article that has just been opened, in case it's going to be
     * listened to. Does nothing while something is being read or the phone is saving power.
     */
    fun prepare(context: Context, articleKey: String, title: String, html: String) {
        val appContext = context.applicationContext
        if (!isIdle() || appContext.getSystemService(PowerManager::class.java).isPowerSaveMode) return
        openingJob?.cancel()
        releaseJob?.cancel()
        openingJob = scope.launch {
            try {
                val next = Opening(articleKey, title, ArticleScriptBuilder.build(title, html), savedVoice(appContext), _state.value.speed)
                ensureActive()
                opening = next
                var samples = 0
                for ((index, chunk) in next.script.chunks.withIndex()) {
                    if (samples >= OPENING_SECONDS * NarrationVoice.SAMPLE_RATE) break
                    withContext(synthesisDispatcher) {
                        val spoken = loadedEngine(appContext).speak(chunk.text, next.voice, next.script.pronunciations, next.speed)
                        next.spoken[index] = spoken
                        samples += spoken.samples.size
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w("Couldn't prepare $articleKey for narration", e)
            } finally {
                releaseEngineWhenIdle()
            }
        }
    }

    /** Stops preparing an article nobody is looking at anymore. What's ready is kept unless [forget] is set. */
    fun stopPreparing(forget: Boolean = false) {
        openingJob?.cancel()
        if (forget) opening = null
    }

    /** Loads the voice where narration is likely to be started from, so that it needn't be waited for. */
    fun warmUp(context: Context) {
        val appContext = context.applicationContext
        if (!isIdle()) return
        releaseJob?.cancel()
        scope.launch {
            try {
                withContext(synthesisDispatcher) { loadedEngine(appContext) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w("Couldn't load the narration voice", e)
            }
            releaseEngineWhenIdle()
        }
    }

    /** Starts an article that [prepare] has been through. Returns false if it hasn't, and [start] is needed. */
    fun startPrepared(context: Context, articleKey: String): Boolean {
        val ready = opening?.takeIf { it.articleKey == articleKey } ?: return false
        start(context, articleKey, ready.title, "", ready)
        return true
    }

    fun start(context: Context, articleKey: String, title: String, html: String) = start(context, articleKey, title, html, null)

    private fun start(context: Context, articleKey: String, title: String, html: String, prepared: Opening?) {
        openingJob?.cancel()
        releaseJob?.cancel()
        startedAtNanos = System.nanoTime()
        // Set at once, so that the service starting alongside doesn't take the player for idle and stop.
        if (isIdle()) {
            _state.value = NarrationState(NarrationStatus.PREPARING, articleKey, title, title, _state.value.speed, savedVoice(context))
        }
        val appContext = context.applicationContext
        this.appContext = appContext
        scope.launch {
            lifecycleLock.withLock {
                upNext.clear()
                startLocked(appContext, articleKey, title, html, prepared = prepared)
            }
        }
    }

    /** Reads [articles] one after another, skipping any that can't be loaded. */
    fun startQueue(context: Context, articles: List<QueuedArticle>) {
        val appContext = context.applicationContext
        this.appContext = appContext
        val first = articles.firstOrNull() ?: return
        // Set at once, so that the service starting alongside doesn't take the player for idle and stop.
        _state.value = NarrationState(NarrationStatus.PREPARING, first.key, first.title, first.title, _state.value.speed, savedVoice(appContext))
        scope.launch {
            lifecycleLock.withLock {
                upNext.clear()
                upNext.addAll(articles)
                if (!startNextQueuedLocked(appContext)) {
                    stopLocked()
                    _state.update { it.copy(status = NarrationStatus.ERROR) }
                }
            }
        }
    }

    private suspend fun startNextQueuedLocked(context: Context, startPaused: Boolean = false): Boolean {
        while (upNext.isNotEmpty()) {
            val next = upNext.removeFirst()
            stopCurrentRun()
            script = null
            _state.value = NarrationState(NarrationStatus.PREPARING, next.key, next.title, next.title, _state.value.speed, savedVoice(context))
            val html = try {
                next.loadHtml()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w("Couldn't load ${next.key} for narration", e)
                continue
            }
            startLocked(context, next.key, next.title, html, startPaused)
            return true
        }
        return false
    }

    private suspend fun startLocked(appContext: Context, articleKey: String, title: String, html: String, startPaused: Boolean = false, prepared: Opening? = null) {
        stopCurrentRun()
        paused = startPaused
        _state.value = NarrationState(NarrationStatus.PREPARING, articleKey, title, title, _state.value.speed, savedVoice(appContext))
        try {
            if (prepared != null) {
                script = prepared.script
            } else {
                coroutineScope {
                    launch(synthesisDispatcher) { loadedEngine(appContext) }
                    script = ArticleScriptBuilder.build(title, html)
                }
            }
            positionChunk = 0
            chunkMillis.clear()
            launchRun()
            if (startPaused) {
                // The first sentences are prepared in the background, ready for when play is pressed.
                _state.update { it.copy(status = NarrationStatus.PAUSED) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.e(e)
            _state.update { it.copy(status = NarrationStatus.ERROR) }
        }
    }

    fun togglePause() {
        if (paused) resume() else pause()
    }

    fun pause() {
        if (_state.value.status == NarrationStatus.IDLE) return
        paused = true
        _state.update { it.copy(status = NarrationStatus.PAUSED) }
    }

    fun resume() {
        if (_state.value.status != NarrationStatus.PAUSED) return
        paused = false
        if (_sleepTimer.value !is SleepTimer.Countdown) setVolume(1f)
        _state.update { it.copy(status = NarrationStatus.PLAYING) }
    }

    /**
     * Moves by about [seconds] of listening, backwards when negative. Playback restarts at the start
     * of the sentence nearest that point, since a sentence is the smallest piece the voice can start from.
     */
    fun skipBy(seconds: Int) {
        scope.launch {
            lifecycleLock.withLock {
                val current = script ?: return@withLock
                if (_state.value.status == NarrationStatus.PREPARING && !paused) return@withLock
                val target = timeShiftedChunk(current, seconds * 1000L)
                if (target == null) {
                    // Past the end: on to the next article, or the last sentence of this one.
                    val context = appContext
                    if (upNext.isNotEmpty() && context != null) {
                        if (!startNextQueuedLocked(context, paused)) stopLocked()
                        return@withLock
                    }
                    if (playingChunk >= current.chunks.lastIndex) return@withLock
                }
                stopCurrentRun()
                positionChunk = target ?: current.chunks.lastIndex
                launchRun()
            }
        }
    }

    /** The sentence to start from to move [shiftMillis] from what's being heard, or null when that's past the end. */
    private fun timeShiftedChunk(current: ArticleScript, shiftMillis: Long): Int? {
        val chunks = current.chunks
        var index = playingChunk.coerceIn(0, chunks.lastIndex)
        val millisPerChar = millisPerChar(current)
        fun duration(i: Int) = chunkMillis[i] ?: (chunks[i].text.length * millisPerChar).toLong()
        if (shiftMillis < 0) {
            var remaining = -shiftMillis - playingIntoMillis
            while (remaining > 0 && index > 0) {
                index--
                remaining -= duration(index)
            }
            return index
        }
        var remaining = shiftMillis - (duration(index) - playingIntoMillis).coerceAtLeast(0)
        index++
        while (index < chunks.size) {
            val length = duration(index)
            if (remaining < length) return index
            remaining -= length
            index++
        }
        return null
    }

    /** How long a character takes to say, from the sentences already played, or a guess before there are any. */
    private fun millisPerChar(current: ArticleScript): Float {
        var millis = 0L
        var chars = 0
        chunkMillis.forEach { (index, length) ->
            current.chunks.getOrNull(index)?.let {
                millis += length
                chars += it.text.length
            }
        }
        return if (chars > 0) millis.toFloat() / chars else ESTIMATED_MILLIS_PER_CHAR / _state.value.speed
    }

    /** Starts a sleep timer of [minutes] of listening, or turns it off when [minutes] is 0. */
    fun setSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        sleepJob = null
        setVolume(1f)
        if (minutes <= 0) {
            _sleepTimer.value = null
            return
        }
        var remaining = minutes * 60_000L
        _sleepTimer.value = SleepTimer.Countdown(remaining)
        sleepJob = scope.launch {
            var last = System.nanoTime()
            while (true) {
                delay(SLEEP_TICK_MILLIS)
                val now = System.nanoTime()
                val elapsed = (now - last) / 1_000_000
                last = now
                // Like a podcast player's timer, it only counts time spent listening.
                if (paused || _state.value.status == NarrationStatus.IDLE) continue
                val secondsBefore = (remaining + 999) / 1000
                remaining -= elapsed
                if (remaining <= 0) {
                    // Stays silent until play is pressed again, so the end of the fade can't come back loud.
                    _sleepTimer.value = null
                    pause()
                    break
                }
                setVolume(if (remaining < SLEEP_FADE_MILLIS) remaining.toFloat() / SLEEP_FADE_MILLIS else 1f)
                if ((remaining + 999) / 1000 != secondsBefore) {
                    _sleepTimer.value = SleepTimer.Countdown(remaining)
                }
            }
        }
    }

    /** Pauses when the article being read ends, with the next queued one, if any, ready to go. */
    fun sleepAtEndOfArticle() {
        sleepJob?.cancel()
        sleepJob = null
        setVolume(1f)
        _sleepTimer.value = SleepTimer.EndOfArticle
    }

    private fun setVolume(level: Float) {
        volume = level
        currentTrack?.setVolume(level)
    }

    fun skipSection(direction: Int) {
        val current = script ?: return
        val section = current.chunks.getOrNull(positionChunk)?.sectionIndex ?: 0
        if (direction > 0 && current.chunks.none { it.sectionIndex > section }) {
            skipToNextArticle()
            return
        }
        restartAt {
            val section = current.chunks.getOrNull(positionChunk)?.sectionIndex ?: 0
            val target = current.chunks.indexOfFirst { it.sectionIndex == section + direction }
            when {
                target >= 0 -> target
                direction < 0 -> 0
                else -> positionChunk
            }
        }
    }

    fun cycleSpeed() {
        _state.update { it.copy(speed = SPEEDS[(SPEEDS.indexOf(it.speed) + 1) % SPEEDS.size]) }
        // Speed is applied by the voice rather than by resampling, so queued audio has to be redone.
        restartAt {
            chunkMillis.clear()
            playingChunk
        }
    }

    /** Switches to the next voice and carries on from the sentence being read. */
    fun cycleVoice() {
        val context = appContext ?: return
        val voice = _state.value.voice.next()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putString(PREF_VOICE, voice.name).apply()
        _state.update { it.copy(voice = voice) }
        restartAt {
            chunkMillis.clear()
            playingChunk
        }
    }

    private fun savedVoice(context: Context): NarrationVoiceType {
        val saved = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(PREF_VOICE, null)
        return NarrationVoiceType.entries.find { it.name == saved } ?: NarrationVoiceType.OTIS
    }

    fun stop() {
        scope.launch {
            lifecycleLock.withLock {
                stopLocked()
            }
        }
    }

    private suspend fun stopLocked() {
        upNext.clear()
        stopCurrentRun()
        script = null
        paused = false
        sleepJob?.cancel()
        sleepJob = null
        _sleepTimer.value = null
        setVolume(1f)
        _state.update { NarrationState(speed = it.speed, voice = it.voice) }
        releaseEngineWhenIdle()
    }

    private fun skipToNextArticle() {
        val context = appContext ?: return
        scope.launch {
            lifecycleLock.withLock {
                if (upNext.isNotEmpty() && !startNextQueuedLocked(context)) {
                    stopLocked()
                }
            }
        }
    }

    private fun restartAt(chunk: () -> Int) {
        scope.launch {
            lifecycleLock.withLock {
                if (script == null) return@launch
                stopCurrentRun()
                positionChunk = chunk()
                launchRun()
            }
        }
    }

    private suspend fun stopCurrentRun() {
        runJob?.cancelAndJoin()
        runJob = null
    }

    private fun isIdle() = _state.value.status.let { it == NarrationStatus.IDLE || it == NarrationStatus.ERROR }

    /** The voice takes a lot of memory, so it's let go once it has gone unused for a while. */
    private fun releaseEngineWhenIdle() {
        releaseJob?.cancel()
        releaseJob = scope.launch {
            delay(ENGINE_IDLE_MILLIS)
            lifecycleLock.withLock {
                if (isIdle()) {
                    withContext(synthesisDispatcher) {
                        engine?.close()
                        engine = null
                    }
                }
            }
        }
    }

    private fun launchRun() {
        val current = script ?: return
        val context = appContext ?: return
        val speed = _state.value.speed
        val voice = _state.value.voice
        val firstChunk = positionChunk
        val prepared = opening?.takeIf { it.script === current && it.voice == voice && it.speed == speed }
        playingChunk = firstChunk
        playingIntoMillis = 0
        runJob = scope.launch {
            val queue = Channel<SpokenChunk>(AUDIO_QUEUE_SIZE)
            // Not a child of this job, so that stopping or skipping needn't wait for the sentence being spoken to finish.
            val producer = scope.launch {
                for (index in firstChunk until current.chunks.size) {
                    val chunk = current.chunks[index]
                    val startNanos = System.nanoTime()
                    val spoken = prepared?.spoken?.get(index) ?: withContext(synthesisDispatcher) {
                        // Preparation may have been in the middle of this very sentence.
                        prepared?.spoken?.get(index) ?: loadedEngine(context).speak(chunk.text, voice, current.pronunciations, speed)
                    }
                    val samples = spoken.samples
                    if (BuildConfig.DEBUG) {
                        val audioSeconds = samples.size.toFloat() / NarrationVoice.SAMPLE_RATE
                        L.d("Narration chunk $index: ${audioSeconds}s of audio in ${(System.nanoTime() - startNanos) / 1_000_000_000f}s")
                    }
                    ensureActive()
                    if (samples.isEmpty()) {
                        L.w("Narration produced no audio for chunk $index")
                        continue
                    }
                    val frames = samples.size + NarrationVoice.SAMPLE_RATE.toLong() * chunk.pauseMillis / 1000
                    chunkMillis[index] = frames * 1000 / NarrationVoice.SAMPLE_RATE
                    queue.send(SpokenChunk(index, samples, chunk.pauseMillis, spoken.wordEnds))
                }
                queue.close()
            }
            val track = createTrack(NarrationVoice.SAMPLE_RATE)
            track.setVolume(volume)
            currentTrack = track
            val queuedClips = ConcurrentLinkedQueue<QueuedClip>()
            val framesPerMilli = NarrationVoice.SAMPLE_RATE / 1000f
            val cuePoller = launch { publishCues(track, queuedClips, framesPerMilli) }
            var framesWritten = 0L
            try {
                track.play()
                setPlaybackStatus(NarrationStatus.BUFFERING)
                // A title is over before the sentence after it is ready, so a few seconds are gathered first.
                val headStart = ArrayDeque<SpokenChunk>()
                while (headStart.sumOf { it.samples.size } < HEAD_START_SECONDS * NarrationVoice.SAMPLE_RATE) {
                    headStart.add(queue.receiveCatching().getOrNull() ?: break)
                }
                while (true) {
                    val spoken = headStart.removeFirstOrNull() ?: queue.receiveCatching().getOrNull() ?: break
                    positionChunk = spoken.index
                    _state.update {
                        it.copy(sectionTitle = current.sectionTitles.getOrElse(current.chunks[spoken.index].sectionIndex) { "" })
                    }
                    if (BuildConfig.DEBUG && framesWritten == 0L) {
                        L.d("Narration first sound ${(System.nanoTime() - startedAtNanos) / 1_000_000} ms after start, prepared: ${prepared != null}")
                    }
                    setPlaybackStatus(NarrationStatus.PLAYING)
                    val clipEnd = framesWritten + spoken.samples.size
                    queuedClips.add(QueuedClip(framesWritten, clipEnd, spoken.index, current.chunks[spoken.index], spoken.wordEnds))
                    writeToTrack(track, spoken.samples)
                    val pauseFrames = NarrationVoice.SAMPLE_RATE * spoken.pauseMillis / 1000
                    writeToTrack(track, FloatArray(pauseFrames))
                    framesWritten = clipEnd + pauseFrames
                    if (headStart.isEmpty() && queue.isEmpty && !queue.isClosedForReceive) {
                        setPlaybackStatus(NarrationStatus.BUFFERING)
                    }
                }
                // Let the track drain what it has buffered before the article is reported finished.
                delay(track.bufferSizeInFrames * 1000L / NarrationVoice.SAMPLE_RATE)
                finished()
            } finally {
                producer.cancel()
                withContext(NonCancellable) { cuePoller.cancelAndJoin() }
                _cue.value = null
                if (currentTrack === track) currentTrack = null
                track.pause()
                track.flush()
                track.release()
            }
        }
    }

    private suspend fun publishCues(track: AudioTrack, clips: ConcurrentLinkedQueue<QueuedClip>, framesPerMilli: Float) {
        while (true) {
            // The head position is a wrapping 32-bit counter of frames actually played.
            val played = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            while ((clips.peek()?.endFrame ?: Long.MAX_VALUE) <= played && clips.size > 1) clips.poll()
            clips.peek()?.let { clip ->
                if (played >= clip.startFrame) {
                    playingChunk = clip.index
                    playingIntoMillis = ((played - clip.startFrame) / framesPerMilli).toLong()
                }
                if (played >= clip.startFrame && clip.chunk.blockId >= 0 && clip.chunk.sourceWordIndices.isNotEmpty()) {
                    val intoClip = (played - clip.startFrame).toInt()
                    val spokenIndex = clip.wordEnds.indexOfFirst { intoClip < it }.let { if (it < 0) clip.wordEnds.lastIndex else it }
                    val sourceIndex = clip.chunk.sourceWordIndices[spokenIndex.coerceAtMost(clip.chunk.sourceWordIndices.lastIndex)]
                    _cue.value = NarrationCue(clip.chunk.blockId, sourceIndex)
                }
            }
            delay(CUE_POLL_MILLIS)
        }
    }

    /** Moves on to the next queued article, or ends narration when there's none. */
    private fun finished() {
        val context = appContext
        scope.launch {
            lifecycleLock.withLock {
                val sleepNow = _sleepTimer.value == SleepTimer.EndOfArticle
                if (sleepNow) _sleepTimer.value = null
                if (context == null || !startNextQueuedLocked(context, startPaused = sleepNow)) {
                    stopLocked()
                }
            }
        }
    }

    private fun setPlaybackStatus(status: NarrationStatus) {
        if (!paused) {
            _state.update { it.copy(status = status) }
        }
    }

    private suspend fun writeToTrack(track: AudioTrack, samples: FloatArray) {
        var offset = 0
        while (offset < samples.size) {
            while (paused) {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.pause()
                delay(50)
            }
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val length = minOf(WRITE_BLOCK_SAMPLES, samples.size - offset)
            val written = track.write(samples, offset, length, AudioTrack.WRITE_BLOCKING)
            if (written < 0) throw IllegalStateException("AudioTrack write failed: $written")
            offset += written
        }
    }

    private fun createTrack(sampleRate: Int): AudioTrack {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build())
            .setAudioFormat(format)
            // A generous buffer keeps playback from starving while synthesis has every big core busy.
            .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT) * 2, sampleRate * Float.SIZE_BYTES))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    /** The voice, loaded if it isn't already. To be called on the synthesis thread. */
    private fun loadedEngine(context: Context): NarrationVoice {
        return engine ?: run {
            removeOldVoices(context)
            NarrationVoice(context).also { engine = it }
        }
    }

    /** Earlier versions unpacked their voices' files here. */
    private fun removeOldVoices(context: Context) {
        File(context.filesDir, "narration").deleteRecursively()
        File(context.noBackupFilesDir, "narration_phonon").deleteRecursively()
    }
}

package org.wikipedia.narration

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.channels.FileChannel
import kotlin.math.roundToInt

enum class NarrationVoiceType(val label: String, val fileName: String) {
    OTIS("Otis", "otis.bin"),
    ELEANOR("Eleanor", "eleanor.bin");

    fun next() = entries[(ordinal + 1) % entries.size]
}

/** A spoken sentence, and the sample at which each of its words ends. */
class SpokenAudio(val samples: FloatArray, val wordEnds: IntArray)

/**
 * Kitten TTS 2 Mini, which speaks as any of the [NarrationVoiceType]s. The model reads sounds rather
 * than spelling, so text goes through [Phonemizer] first. Every call has to come from the same thread.
 */
class NarrationVoice(private val context: Context) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val phonemizer: Phonemizer
    private val vocabulary: Map<Char, Long>
    private val styles = mutableMapOf<NarrationVoiceType, FloatBuffer>()

    init {
        val symbols = JSONObject(String(asset("vocab.json"), Charsets.UTF_8))
        vocabulary = symbols.keys().asSequence().associate { it[0] to symbols.getLong(it) }
        val spelling = JSONObject(String(asset("g2p_config.json"), Charsets.UTF_8))
        val guesser = SpellingGuesser(asset("g2p.safetensors"), spelling.getString("grapheme_chars"), spelling.getString("phoneme_chars"))
        phonemizer = Phonemizer(PronunciationLexicon(asset("lexicon.tsv")), guesser)
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
        }
        // The model is stored uncompressed in the APK, so it can be mapped instead of copied out first.
        session = context.assets.openFd("$ASSET_DIR/model.onnx").use { file ->
            file.createInputStream().use { stream ->
                environment.createSession(stream.channel.map(FileChannel.MapMode.READ_ONLY, file.startOffset, file.length), options)
            }
        }
    }

    fun speak(text: String, type: NarrationVoiceType, page: PagePronunciations, speed: Float): SpokenAudio {
        val words = text.split(' ')
        val sounds = phonemizer.phonemize(words, page).toMutableList()
        // Headings have no stop of their own, and the voice needs one to end on a falling tone.
        if (sounds.last().lastOrNull()?.let { it in ".!?" } != true) sounds[sounds.lastIndex] = sounds.last().trimEnd(',', ';', ':') + "."
        val wordEnds = IntArray(words.size)
        val pieces = mutableListOf<FloatArray>()
        var length = 0
        var first = 0
        while (first < words.size) {
            var last = first
            var tokens = sounds[first].length
            while (last + 1 < words.size && tokens + 1 + sounds[last + 1].length <= MAX_SOUNDS) tokens += 1 + sounds[++last].length
            val spoken = speakPiece(sounds.subList(first, last + 1), type, speed)
            spoken.wordEnds.forEachIndexed { i, end -> wordEnds[first + i] = length + end }
            pieces.add(spoken.samples)
            length += spoken.samples.size
            first = last + 1
        }
        val samples = FloatArray(length)
        var offset = 0
        pieces.forEach { it.copyInto(samples, offset); offset += it.size }
        return SpokenAudio(samples, wordEnds)
    }

    private fun speakPiece(sounds: List<String>, type: NarrationVoiceType, speed: Float): SpokenAudio {
        val ids = mutableListOf(EDGE_TOKEN)
        val lastTokenOfWord = IntArray(sounds.size)
        sounds.forEachIndexed { i, word ->
            if (i > 0) ids.add(vocabulary.getValue(' '))
            word.forEach { sound -> vocabulary[sound]?.let(ids::add) }
            lastTokenOfWord[i] = ids.lastIndex
        }
        ids.add(END_TOKEN)
        ids.add(EDGE_TOKEN)

        // Each voice holds a style for every length of input.
        val styles = styles.getOrPut(type) { ByteBuffer.wrap(asset(type.fileName)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer() }
        val row = (ids.size - 1).coerceAtMost(styles.capacity() / STYLE_SIZE - 1)
        val style = FloatArray(STYLE_SIZE) { styles.get(row * STYLE_SIZE + it) }

        val idTensor = OnnxTensor.createTensor(environment, LongBuffer.wrap(ids.toLongArray()), longArrayOf(1, ids.size.toLong()))
        val styleTensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(style), longArrayOf(1, STYLE_SIZE.toLong()))
        val speedTensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(floatArrayOf(speed)), longArrayOf(1))
        val (waveform, durations) = idTensor.use {
            styleTensor.use {
                speedTensor.use {
                    session.run(mapOf("input_ids" to idTensor, "style" to styleTensor, "speed" to speedTensor)).use { result ->
                        result.get("waveform").get().value as FloatArray to result.get("durations").get().value as LongArray
                    }
                }
            }
        }
        return trim(waveform, durations, lastTokenOfWord)
    }

    /** Cuts the silence around a clip, since the script adds its own pauses, and finds where its words end. */
    private fun trim(waveform: FloatArray, durations: LongArray, lastTokenOfWord: IntArray): SpokenAudio {
        val samplesPerFrame = (waveform.size / durations.sum().coerceAtLeast(1).toFloat()).roundToInt().coerceAtLeast(1)
        val lead = (durations.first() - 1).coerceAtLeast(0).toInt() * samplesPerFrame
        val trail = (durations.last() - 1).coerceAtLeast(0).toInt() * samplesPerFrame
        val samples = if (lead + trail + samplesPerFrame < waveform.size) waveform.copyOfRange(lead, waveform.size - trail) else waveform
        val start = if (samples === waveform) 0 else lead
        for (i in samples.indices) samples[i] = samples[i].coerceIn(-1f, 1f)
        // Short fades, so that a cut can't click.
        val fade = minOf(FADE_SAMPLES, samples.size / 8)
        for (i in 0 until fade) {
            samples[i] *= i / fade.toFloat()
            samples[samples.lastIndex - i] *= i / fade.toFloat()
        }
        val tokenEnds = IntArray(durations.size)
        var frames = 0L
        durations.forEachIndexed { i, duration ->
            frames += duration
            tokenEnds[i] = (frames * samplesPerFrame - start).toInt().coerceIn(0, samples.size)
        }
        return SpokenAudio(samples, IntArray(lastTokenOfWord.size) { tokenEnds[lastTokenOfWord[it]] })
    }

    private fun asset(name: String) = context.assets.open("$ASSET_DIR/$name").use { it.readBytes() }

    override fun close() = session.close()

    companion object {
        const val SAMPLE_RATE = 24000
        private const val ASSET_DIR = "narration_kitten"
        private const val STYLE_SIZE = 256
        private const val EDGE_TOKEN = 0L
        private const val END_TOKEN = 10L
        private const val FADE_SAMPLES = 120
        // The length the voice was trained up to.
        private const val MAX_SOUNDS = 350
    }
}

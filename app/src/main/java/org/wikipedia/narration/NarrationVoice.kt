package org.wikipedia.narration

import android.content.Context
import android.system.Os
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import org.wikipedia.BuildConfig
import java.io.File

/**
 * [respellsLatin]: Supertonic says scientific names better from an English-style respelling, while
 * Phonon pauses at the respelling's hyphens and does better with the names as written.
 */
enum class NarrationVoiceType(val label: String, val respellsLatin: Boolean) {
    PHONON("Phonon", false),
    SUPERTONIC("Supertonic", true);

    fun next() = entries[(ordinal + 1) % entries.size]
}

/** An on-device voice. Every call has to come from the same thread, since neither engine is thread safe. */
interface NarrationVoice : AutoCloseable {
    val sampleRate: Int

    /** Whether [speak] applies the speed itself; if not, playback is time-stretched instead. */
    val appliesSpeed: Boolean

    fun speak(text: String, speed: Float): FloatArray

    companion object {
        private const val WARM_UP_SENTENCE = "This sentence by Ada Milbanke is never played, and is about as long as a typical sentence in an article."
        internal val synthesisThreads get() = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

        fun create(type: NarrationVoiceType, context: Context): NarrationVoice {
            val voice = when (type) {
                NarrationVoiceType.PHONON -> PhononVoice(context)
                NarrationVoiceType.SUPERTONIC -> SupertonicVoice(context)
            }
            // The first full-length sentence is by far the slowest, so that cost is paid here rather than mid-article.
            voice.speak(WARM_UP_SENTENCE, 1f)
            return voice
        }
    }
}

private class SupertonicVoice(context: Context) : NarrationVoice {
    private val tts = OfflineTts(context.assets, OfflineTtsConfig(
        model = OfflineTtsModelConfig(
            supertonic = OfflineTtsSupertonicModelConfig(
                durationPredictor = "$ASSET_DIR/duration_predictor.int8.onnx",
                textEncoder = "$ASSET_DIR/text_encoder.int8.onnx",
                vectorEstimator = "$ASSET_DIR/vector_estimator.int8.onnx",
                vocoder = "$ASSET_DIR/vocoder.int8.onnx",
                ttsJson = "$ASSET_DIR/tts.json",
                unicodeIndexer = "$ASSET_DIR/unicode_indexer.bin",
                voiceStyle = "$ASSET_DIR/voice.bin"
            ),
            numThreads = NarrationVoice.synthesisThreads,
            provider = "cpu"
        )
    ))

    override val sampleRate = tts.sampleRate()
    override val appliesSpeed = true

    override fun speak(text: String, speed: Float): FloatArray {
        return tts.generateWithConfig(text, GenerationConfig(
            speed = speed * BASE_SPEAKING_RATE,
            sid = SPEAKER_ID,
            numSteps = SYNTHESIS_STEPS,
            extra = mapOf("lang" to "en")
        )).samples
    }

    override fun close() = tts.release()

    private companion object {
        const val ASSET_DIR = "narration"
        const val SPEAKER_ID = 5
        const val SYNTHESIS_STEPS = 5
        const val BASE_SPEAKING_RATE = 1.05f
    }
}

private class PhononVoice(context: Context) : NarrationVoice {
    private val tts: PhononTTS

    init {
        // Rayon sizes its thread pool once, from this variable, on the first load in the process.
        Os.setenv("RAYON_NUM_THREADS", NarrationVoice.synthesisThreads.toString(), true)
        tts = PhononTTS(unpackModel(context).absolutePath, "en")
    }

    override val sampleRate = SAMPLE_RATE
    override val appliesSpeed = false

    override fun speak(text: String, speed: Float): FloatArray {
        val pieces = mutableListOf<FloatArray>()
        tts.speak(text) { pieces.add(it); true }
        val audio = FloatArray(pieces.sumOf { it.size })
        var offset = 0
        pieces.forEach { it.copyInto(audio, offset); offset += it.size }
        return audio
    }

    override fun close() = tts.close()

    private companion object {
        const val ASSET_DIR = "narration_phonon"
        const val SAMPLE_RATE = 24000

        /** The library loads its model from a folder on disk, not from inside the APK. */
        fun unpackModel(context: Context): File {
            val target = File(context.noBackupFilesDir, ASSET_DIR)
            val marker = File(target, ".unpacked-${BuildConfig.VERSION_CODE}")
            if (!marker.exists()) {
                target.deleteRecursively()
                target.mkdirs()
                context.assets.list(ASSET_DIR).orEmpty().forEach { name ->
                    context.assets.open("$ASSET_DIR/$name").use { input -> File(target, name).outputStream().use { input.copyTo(it) } }
                }
                marker.createNewFile()
            }
            return target
        }
    }
}

package org.wikipedia.narration

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Guesses how a word in no dictionary is said, from its spelling. This runs the small model that
 * Kitten was trained with (graphemes_to_phonemes_en_us, a BART with one layer on each side). It is
 * small enough that plain loops take a few milliseconds a word.
 */
class SpellingGuesser(safetensors: ByteArray, private val graphemes: String, private val phonemes: String) {
    private class Matrix(val rows: Int, val columns: Int, val values: FloatArray)

    private val tensors: Map<String, Matrix>
    private val shared: Matrix
    private val memo = HashMap<String, String>()

    init {
        val buffer = ByteBuffer.wrap(safetensors).order(ByteOrder.LITTLE_ENDIAN)
        val headerLength = buffer.getLong(0).toInt()
        val header = Json.parseToJsonElement(String(safetensors, HEADER_START, headerLength, Charsets.UTF_8)).jsonObject
        tensors = header.filterKeys { it != "__metadata__" }.mapValues { (_, entry) ->
            val shape = entry.jsonObject.getValue("shape").jsonArray.map { it.jsonPrimitive.int }
            val offsets = entry.jsonObject.getValue("data_offsets").jsonArray.map { it.jsonPrimitive.int }
            val values = FloatArray((offsets[1] - offsets[0]) / Float.SIZE_BYTES)
            buffer.position(HEADER_START + headerLength + offsets[0])
            buffer.slice().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(values)
            if (shape.size == 1) Matrix(1, shape[0], values) else Matrix(shape[0], shape[1], values)
        }
        shared = tensors.getValue("model.shared.weight")
    }

    fun guess(word: String): String = memo.getOrPut(word) {
        word.filter { it != '_' && it in graphemes }.chunked(MAX_LENGTH - 2).joinToString("") { guessPiece(it) }
    }

    private fun guessPiece(piece: String): String {
        val input = intArrayOf(START) + piece.map { graphemes.indexOf(it) } + END
        val encoded = encoderLayer(embed("encoder", input))
        var output = intArrayOf(START)
        while (output.size < MAX_LENGTH - 1) {
            val next = mostLikely(decoderLayer(embed("decoder", output), encoded))
            if (next == END) break
            output += next
        }
        return output.filter { it > UNKNOWN }.map { phonemes[it] }.joinToString("")
    }

    private fun weights(name: String) = tensors.getValue("model.$name")

    private fun embed(side: String, tokens: IntArray): Matrix {
        val size = shared.columns
        val positions = weights("$side.embed_positions.weight")
        val out = Matrix(tokens.size, size, FloatArray(tokens.size * size) { i ->
            shared.values[tokens[i / size] * size + i % size] + positions.values[(i / size + POSITION_OFFSET) * size + i % size]
        })
        return normalize(out, "$side.layernorm_embedding")
    }

    private fun encoderLayer(input: Matrix): Matrix {
        val layer = "encoder.layers.0"
        val attended = normalize(sum(input, attend("$layer.self_attn", input, input, causal = false)), "$layer.self_attn_layer_norm")
        return feedForward(layer, attended)
    }

    private fun decoderLayer(input: Matrix, encoded: Matrix): Matrix {
        val layer = "decoder.layers.0"
        val attended = normalize(sum(input, attend("$layer.self_attn", input, input, causal = true)), "$layer.self_attn_layer_norm")
        val crossed = normalize(sum(attended, attend("$layer.encoder_attn", attended, encoded, causal = false)), "$layer.encoder_attn_layer_norm")
        return feedForward(layer, crossed)
    }

    private fun feedForward(layer: String, input: Matrix): Matrix {
        val hidden = linear("$layer.fc1", input)
        for (i in hidden.values.indices) hidden.values[i] = gelu(hidden.values[i])
        return normalize(sum(input, linear("$layer.fc2", hidden)), "$layer.final_layer_norm")
    }

    private fun attend(name: String, from: Matrix, to: Matrix, causal: Boolean): Matrix {
        val queries = linear("$name.q_proj", from)
        val keys = linear("$name.k_proj", to)
        val values = linear("$name.v_proj", to)
        val size = from.columns
        val mixed = Matrix(from.rows, size, FloatArray(from.rows * size))
        for (row in 0 until from.rows) {
            val visible = if (causal) row + 1 else to.rows
            val scores = FloatArray(visible) { dot(queries, row, keys, it) / sqrt(size.toFloat()) }
            val top = scores.max()
            var total = 0f
            for (i in scores.indices) {
                scores[i] = exp(scores[i] - top)
                total += scores[i]
            }
            for (i in scores.indices) {
                val share = scores[i] / total
                for (c in 0 until size) mixed.values[row * size + c] += share * values.values[i * size + c]
            }
        }
        return linear("$name.out_proj", mixed)
    }

    private fun linear(name: String, input: Matrix): Matrix {
        val weight = weights("$name.weight")
        val bias = weights("$name.bias").values
        return Matrix(input.rows, weight.rows, FloatArray(input.rows * weight.rows) { i ->
            dot(input, i / weight.rows, weight, i % weight.rows) + bias[i % weight.rows]
        })
    }

    private fun dot(a: Matrix, aRow: Int, b: Matrix, bRow: Int): Float {
        val aStart = aRow * a.columns
        val bStart = bRow * b.columns
        var total = 0f
        for (i in 0 until a.columns) total += a.values[aStart + i] * b.values[bStart + i]
        return total
    }

    private fun sum(a: Matrix, b: Matrix) = Matrix(a.rows, a.columns, FloatArray(a.values.size) { a.values[it] + b.values[it] })

    private fun normalize(input: Matrix, name: String): Matrix {
        val scale = weights("$name.weight").values
        val shift = weights("$name.bias").values
        val out = FloatArray(input.values.size)
        for (row in 0 until input.rows) {
            val start = row * input.columns
            var mean = 0f
            for (i in 0 until input.columns) mean += input.values[start + i]
            mean /= input.columns
            var variance = 0f
            for (i in 0 until input.columns) variance += (input.values[start + i] - mean).let { it * it }
            val deviation = sqrt(variance / input.columns + NORM_EPSILON)
            for (i in 0 until input.columns) out[start + i] = (input.values[start + i] - mean) / deviation * scale[i] + shift[i]
        }
        return Matrix(input.rows, input.columns, out)
    }

    private fun mostLikely(hidden: Matrix): Int {
        val bias = tensors.getValue("final_logits_bias").values
        return (0 until shared.rows).maxBy { dot(hidden, hidden.rows - 1, shared, it) + bias[it] }
    }

    private fun gelu(x: Float): Float {
        // The error function, by Abramowitz and Stegun's formula 7.1.26.
        val z = abs(x) / sqrt(2f)
        val t = 1f / (1f + 0.3275911f * z)
        val tail = t * (0.254829592f + t * (-0.284496736f + t * (1.421413741f + t * (-1.453152027f + t * 1.061405429f)))) * exp(-z * z)
        val erf = if (x < 0) tail - 1f else 1f - tail
        return 0.5f * x * (1f + erf)
    }

    private companion object {
        const val HEADER_START = 8
        const val START = 1
        const val END = 2
        const val UNKNOWN = 3
        const val MAX_LENGTH = 64
        const val POSITION_OFFSET = 2
        const val NORM_EPSILON = 1e-5f
    }
}

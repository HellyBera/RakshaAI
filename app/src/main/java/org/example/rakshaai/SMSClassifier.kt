package org.example.rakshaai

import android.content.Context
import org.json.JSONObject
import java.util.Locale
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Offline TF-IDF + Logistic Regression inference that mirrors scikit-learn.
 *
 * The score is the model's estimate that the wording resembles SPAM in its
 * training data. It is not a phishing or fraud probability.
 */
class SMSClassifier internal constructor(modelJson: String) {

    constructor(context: Context) : this(
        context.assets.open("sms_model.json")
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
    )

    /**
     * @param probability spam-model score in [0, 1]
     * @param knownTokens words of this message that exist in the model vocabulary
     * @param totalTokens words found in this message
     */
    data class Prediction(
        val probability: Double,
        val knownTokens: Int,
        val totalTokens: Int
    ) {
        /** True when the model has seen too little of this text to judge it. */
        val limitedCoverage: Boolean
            get() = totalTokens == 0 || knownTokens * 2 < totalTokens
    }

    private val vocabulary = HashMap<String, Int>()
    private val idf: DoubleArray
    private val coefficients: DoubleArray
    private val intercept: Double
    private val minN: Int
    private val maxN: Int

    // Equivalent of Python's (?u)\b\w\w+\b. The bare \w class differs between
    // Android (ICU), desktop Java and Python, so the categories are explicit.
    private val tokenRegex = Regex("""[\p{L}\p{N}_]{2,}""")

    init {
        val json = JSONObject(modelJson)

        // Fail loudly if the export uses settings this code does not implement.
        require(json.optString("norm", "l2") == "l2") { "Only l2 norm is supported" }
        require(!json.optBoolean("sublinear_tf", false)) { "sublinear_tf is not supported" }
        require(json.optBoolean("use_idf", true)) { "use_idf=false is not supported" }

        val idfJson = json.getJSONArray("idf")
        idf = DoubleArray(idfJson.length()) { idfJson.getDouble(it) }

        val coefJson = json.getJSONArray("coefficients")
        coefficients = DoubleArray(coefJson.length()) { coefJson.getDouble(it) }

        require(idf.size == coefficients.size) { "idf and coefficient sizes differ" }

        val vocabJson = json.getJSONObject("vocabulary")
        val keys = vocabJson.keys()
        while (keys.hasNext()) {
            val term = keys.next().toString()
            val index = vocabJson.getInt(term)
            require(index in idf.indices) { "Vocabulary index out of range" }
            vocabulary[term] = index
        }
        require(vocabulary.size == idf.size) { "Vocabulary size differs from idf size" }

        val ngramJson = json.getJSONArray("ngram_range")
        minN = ngramJson.getInt(0)
        maxN = ngramJson.getInt(1)
        require(minN >= 1 && maxN >= minN) { "Invalid ngram_range" }

        intercept = json.getDouble("intercept")
    }

    fun predictSpamProbability(message: String): Double = predict(message).probability

    fun predict(message: String): Prediction {
        val tokens = tokenRegex
            .findAll(message.lowercase(Locale.ROOT))
            .map { it.value }
            .toList()

        val counts = HashMap<Int, Double>()

        for (n in minN..maxN) {
            for (i in 0..tokens.size - n) {
                val term = if (n == 1) {
                    tokens[i]
                } else {
                    tokens.subList(i, i + n).joinToString(" ")
                }
                val index = vocabulary[term] ?: continue
                counts[index] = (counts[index] ?: 0.0) + 1.0
            }
        }

        var squaredSum = 0.0
        var dot = 0.0
        for ((index, count) in counts) {
            val value = count * idf[index]
            squaredSum += value * value
            dot += value * coefficients[index]
        }

        val norm = sqrt(squaredSum)
        val score = if (norm > 0.0) intercept + dot / norm else intercept

        return Prediction(
            probability = sigmoid(score),
            knownTokens = tokens.count { vocabulary.containsKey(it) },
            totalTokens = tokens.size
        )
    }

    private fun sigmoid(value: Double): Double {
        return if (value >= 0) {
            1.0 / (1.0 + exp(-value))
        } else {
            val e = exp(value)
            e / (1.0 + e)
        }
    }
}

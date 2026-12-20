package com.example.domain

import android.util.Log
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import org.json.JSONObject

data class SentimentResult(
    val dominantTone: String,
    val joyScore: Int,
    val energyScore: Int,
    val melancholyScore: Int,
    val nostalgiaScore: Int,
    val summary: String,
    /** True when this came from the keyword heuristic, not a model. */
    val isEstimate: Boolean = false
)

object SentimentAnalyzer {
    private const val TAG = "SentimentAnalyzer"

    suspend fun analyzeLyrics(
        lyrics: String,
        providerId: String = com.example.network.llm.LlmProviderFactory.PROVIDER_GEMINI_NANO,
        context: Context? = null
    ): SentimentResult = withContext(Dispatchers.IO) {
        if (lyrics.isNotBlank()) {
            // Use the provider the user selected. It may be unavailable
            // (e.g. Nano on an emulator) — an expected state, so skip
            // silently before the labelled heuristic estimate.
            val provider = try {
                com.example.network.llm.LlmProviderFactory.create(providerId, context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (provider != null) {
            if (provider.checkReady()) {
                try {
                    val prompt = """
                        Analyze the emotional tone and sentiment of these song lyrics. 
                        Provide percentages (0-100 sum to 100) for Joy, Energy, Melancholy, and Nostalgia, determine the dominant emotional tone, and write a 1-sentence poetic summary.
                        Return valid JSON with keys: dominantTone (string), joyScore (int), energyScore (int), melancholyScore (int), nostalgiaScore (int), summary (string).

                        Lyrics:
                        $lyrics
                    """.trimIndent()

                    val candidate = provider.generate(prompt, temperature = 0.3f, maxTokens = 400, expectJson = true).text
                    val json = JSONObject(JsonExtractor.extractObject(candidate) ?: throw IllegalStateException("No complete JSON object in model response"))
                    return@withContext SentimentResult(
                        dominantTone = json.optString("dominantTone", "Energetic"),
                        joyScore = json.optInt("joyScore", 35),
                        energyScore = json.optInt("energyScore", 40),
                        melancholyScore = json.optInt("melancholyScore", 15),
                        nostalgiaScore = json.optInt("nostalgiaScore", 10),
                        summary = json.optString("summary", "High energy pulse with uplifting lyrical themes.")
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Handled fallback, not an error state — warn without a stack trace.
                    Log.w(TAG, "Sentiment analysis failed; using heuristic estimate: ${e.message}")
                }
            } else {
                Log.i(TAG, "Selected provider unavailable; using heuristic sentiment estimate")
            }
            }
        }

        // Heuristic fallback sentiment analysis
        val lower = lyrics.lowercase(Locale.ROOT)
        val joyWords = listOf("hope", "light", "smile", "joy", "sun", "أمل", "نور", "فرح", "سعادة")
        val energyWords = listOf("fire", "burn", "run", "fast", "night", "neon", "شعلة", "نار", "سرعة")
        val melancholyWords = listOf("rain", "tear", "alone", "dark", "shadow", "حزن", "دموع", "وحدة", "ظلام")
        val nostalgiaWords = listOf("memory", "past", "old", "time", "dream", "ذكريات", "أمس", "حنين", "حلم")

        // Count occurrences (not just presence), with equal +1 smoothing so
        // no tone is biased when nothing matches.
        fun occurrences(words: List<String>): Int =
            words.sumOf { w -> lower.split(w).size - 1 } + 1
        val joyCount = occurrences(joyWords)
        val energyCount = occurrences(energyWords)
        val melCount = occurrences(melancholyWords)
        val nosCount = occurrences(nostalgiaWords)

        val total = joyCount + energyCount + melCount + nosCount
        var joyPct = (joyCount * 100) / total
        var energyPct = (energyCount * 100) / total
        var melPct = (melCount * 100) / total
        var nosPct = (nosCount * 100) / total
        // Give the rounding remainder to the largest share so scores sum to 100.
        val remainder = 100 - (joyPct + energyPct + melPct + nosPct)
        when (maxOf(joyPct, energyPct, melPct, nosPct)) {
            joyPct -> joyPct += remainder
            energyPct -> energyPct += remainder
            melPct -> melPct += remainder
            else -> nosPct += remainder
        }

        val dominant = when {
            energyPct >= joyPct && energyPct >= melPct && energyPct >= nosPct -> "High Energy & Drive"
            joyPct >= energyPct && joyPct >= melPct && joyPct >= nosPct -> "Euphoric & Uplifting"
            melPct >= energyPct && melPct >= joyPct && melPct >= nosPct -> "Melancholic & Reflective"
            else -> "Nostalgic & Atmospheric"
        }

        SentimentResult(
            dominantTone = dominant,
            joyScore = joyPct,
            energyScore = energyPct,
            melancholyScore = melPct,
            nostalgiaScore = nosPct,
            summary = "Estimated from keyword frequency; no model was available.",
            isEstimate = true
        )
    }

    fun getWordSentimentColor(word: String): androidx.compose.ui.graphics.Color {
        val w = word.lowercase(Locale.ROOT).trim()
        val joy = listOf("hope", "light", "smile", "joy", "sun", "free", "أمل", "نور", "فرح", "حرية")
        val energy = listOf("fire", "burn", "run", "fast", "night", "neon", "beat", "شعلة", "نار", "سرعة", "نبض")
        val melancholy = listOf("rain", "tear", "alone", "dark", "shadow", "cold", "حزن", "دموع", "وحدة", "ظلام", "برد")
        val nostalgia = listOf("memory", "past", "old", "time", "dream", "echo", "ذكريات", "أمس", "حنين", "حلم", "صدى")

        return when {
            joy.any { w.contains(it) } -> androidx.compose.ui.graphics.Color(0xFF00E676) // Green (Joy)
            energy.any { w.contains(it) } -> androidx.compose.ui.graphics.Color(0xFFD71920) // Red (Energy)
            melancholy.any { w.contains(it) } -> androidx.compose.ui.graphics.Color(0xFF2979FF) // Blue (Melancholy)
            nostalgia.any { w.contains(it) } -> androidx.compose.ui.graphics.Color(0xFF7C4DFF) // Purple (Nostalgia)
            else -> androidx.compose.ui.graphics.Color.Transparent
        }
    }
}

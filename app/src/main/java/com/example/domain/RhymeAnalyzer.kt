package com.example.domain

import android.util.Log
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class RhymeResult(
    val exactRhymes: List<String>,
    val slantRhymes: List<String>,
    val synonyms: List<String>
)

object RhymeAnalyzer {
    private const val TAG = "RhymeAnalyzer"

    /**
     * Returns null when no provider can answer. There is deliberately no
     * built-in rhyme list: fixed English suggestions for an Arabic query
     * would look like results while being unrelated to the word.
     */
    suspend fun findRhymes(
        lineOrWord: String,
        providerId: String = com.example.network.llm.LlmProviderFactory.PROVIDER_GEMINI_NANO,
        context: Context? = null
    ): RhymeResult? = withContext(Dispatchers.IO) {
        val cleanQuery = lineOrWord.trim().split("\\s+".toRegex()).lastOrNull() ?: lineOrWord

        if (cleanQuery.isNotBlank()) {
            try {
                val prompt = """
                    Provide rhyming words, slant rhymes, and poetic synonyms for the following word or line from song lyrics: "$lineOrWord" (focusing on the ending word "$cleanQuery").
                    Return valid JSON with keys:
                    - exactRhymes (array of strings, e.g. 5-8 exact rhymes)
                    - slantRhymes (array of strings, e.g. 5-8 slant/near rhymes)
                    - synonyms (array of strings, e.g. 3-5 poetic synonyms)
                """.trimIndent()

                val provider = com.example.network.llm.LlmProviderFactory.create(providerId, context)
                if (!provider.checkReady()) return@withContext null
                val candidate = provider.generate(prompt, temperature = 0.5f, maxTokens = 400, expectJson = true).text
                val json = JSONObject(JsonExtractor.extractObject(candidate) ?: throw IllegalStateException("No complete JSON object in model response"))

                fun parseArray(key: String): List<String> {
                    val arr = json.optJSONArray(key) ?: JSONArray()
                    val list = mutableListOf<String>()
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i)
                        if (item.isNotBlank()) list.add(item)
                    }
                    return list
                }

                val result = RhymeResult(
                    exactRhymes = parseArray("exactRhymes"),
                    slantRhymes = parseArray("slantRhymes"),
                    synonyms = parseArray("synonyms")
                )
                return@withContext result.takeIf {
                    it.exactRhymes.isNotEmpty() || it.slantRhymes.isNotEmpty() || it.synonyms.isNotEmpty()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Null return is the unavailable signal; the dialog shows it.
                Log.w(TAG, "Rhyme generation unavailable: ${e.message}")
            }
        }
        null
    }
}

package com.example.network.llm

import com.example.BuildConfig
import com.example.network.ApiClient
import com.example.network.GeminiGenerateRequest

class GeminiLlmProvider : LlmProvider {
    override val id: String = LlmProviderFactory.PROVIDER_GEMINI
    override val displayName: String = "Gemini (Google)"

    override fun isAvailable(): Boolean =
        BuildConfig.GEMINI_API_KEY.isNotBlank() && !BuildConfig.GEMINI_API_KEY.startsWith("MY_")

    override suspend fun generate(
        prompt: String,
        systemPrompt: String?,
        temperature: Float,
        maxTokens: Int,
        expectJson: Boolean
    ): LlmResponse {
        if (!isAvailable()) throw LlmException("Gemini API key not configured")
        val request = GeminiGenerateRequest(
            contents = listOf(
                com.example.network.GeminiContent(
                    parts = listOf(com.example.network.GeminiPart(text = prompt))
                )
            ),
            systemInstruction = systemPrompt?.let {
                com.example.network.GeminiContent(parts = listOf(com.example.network.GeminiPart(text = it)))
            },
            generationConfig = com.example.network.GeminiGenerationConfig(
                temperature = temperature,
                maxOutputTokens = maxTokens.coerceAtLeast(1),
                responseMimeType = if (expectJson) "application/json" else null
            )
        )
        val resp = ApiClient.geminiService.generateContent(BuildConfig.GEMINI_API_KEY, request)
        if (!resp.isSuccessful) {
            val detail = try {
                resp.errorBody()?.string()?.take(300)?.trim()
            } catch (e: Exception) {
                null
            }
            throw LlmException("Gemini HTTP ${resp.code()}" + if (detail.isNullOrBlank()) "" else ": $detail")
        }
        val body = resp.body() ?: throw LlmException("Empty Gemini response")
        val candidate = body.candidates?.firstOrNull()
        val text = candidate?.content?.parts
            ?.mapNotNull { it.text }
            ?.joinToString("")
            ?.trim()
            .orEmpty()
        if (text.isEmpty()) {
            val reason = candidate?.finishReason ?: body.promptFeedback?.blockReason
            throw LlmException(
                if (reason.isNullOrBlank()) "Empty content from Gemini"
                else "Gemini returned no content ($reason)"
            )
        }
        return LlmResponse(
            text = text,
            providerId = id,
            model = "gemini-2.5-flash",
            finishReason = candidate?.finishReason
        )
    }
}
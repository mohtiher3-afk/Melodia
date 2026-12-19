package com.example.network.llm

/**
 * Abstraction over a Large Language Model backend.
 *
 * Implementations must be stateless and safe to call from a coroutine.
 * All network/IO errors are propagated as exceptions so callers can
 * decide on retry/fallback policy.
 */
interface LlmProvider {
    /** Stable identifier used for logging, settings and telemetry. */
    val id: String

    /** Human readable name shown in the UI. */
    val displayName: String

    /** Whether static prerequisites are configured; device-local support may be checked in generate(). */
    fun isAvailable(): Boolean

    /**
     * Authoritative readiness check for coroutine call sites. Defaults to
     * [isAvailable]; providers with async device checks (e.g. Gemini Nano via
     * AICore) override this so gates fail before generate() is attempted.
     */
    suspend fun checkReady(): Boolean = isAvailable()

    /**
     * Generate a text completion.
     *
     * @param prompt user prompt.
     * @param systemPrompt optional system/instruction prompt.
     * @param temperature sampling temperature (0..2). Provider may clamp.
     * @param maxTokens maximum output tokens.
     * @param expectJson caller will parse the reply as JSON; providers that
     * support structured output should request it.
     */
    suspend fun generate(
        prompt: String,
        systemPrompt: String? = null,
        temperature: Float = 0.7f,
        maxTokens: Int = 1024,
        expectJson: Boolean = false
    ): LlmResponse
}

data class LlmResponse(
    val text: String,
    val providerId: String,
    val model: String? = null,
    val finishReason: String? = null
)

class LlmException(message: String, cause: Throwable? = null) : Exception(message, cause)

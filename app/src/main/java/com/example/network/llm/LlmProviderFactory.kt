package com.example.network.llm

import com.example.BuildConfig

/**
 * Central registry for LLM providers. Providers are selected by id and
 * can be switched at runtime (e.g. from Settings) without re-creating
 * network clients. Cloud provider quotas and prices can change; only the local
 * Gemini Nano provider avoids per-request API billing, subject to device support.
 */
object LlmProviderFactory {

    // Cloud providers may require a key and may incur charges after any free quota.
    const val PROVIDER_GEMINI = "gemini"
    const val PROVIDER_GEMINI_NANO = "gemini_nano"
    const val PROVIDER_GEMMA3_LOCAL = "gemma3_local"

    // Optional cloud-compatible providers; do not assume they have a free tier.
    const val PROVIDER_OPENROUTER = "openrouter"
    const val PROVIDER_HUGGINGFACE = "huggingface"
    const val PROVIDER_TOGETHER = "together"

    /**
     * Creates the appropriate LlmProvider based on the given id.
     * Cloud providers are optional. Gemini Nano runs locally when supported by AICore.
     */
    /**
     * The Gemma provider owns a ~600 MB native engine. It is cached here so
     * the engine is loaded once and reused; creating a provider per call
     * (the old behavior) reloaded the model on every generation and leaked
     * the previous engine. Call [closeGemma] when the user switches away
     * from Gemma or deletes its model.
     */
    @Volatile
    private var cachedGemma: Gemma3LocalLlmProvider? = null

    fun closeGemma() {
        synchronized(this) {
            cachedGemma?.close()
            cachedGemma = null
        }
    }

    fun create(id: String, context: android.content.Context? = null): LlmProvider = when (id) {
        PROVIDER_GEMINI -> GeminiLlmProvider()
        PROVIDER_GEMINI_NANO -> GeminiNanoLlmProvider()
        PROVIDER_GEMMA3_LOCAL -> synchronized(this) {
            cachedGemma ?: Gemma3LocalLlmProvider(
                (context ?: throw IllegalStateException("Context required for Gemma3LocalLlmProvider"))
                    .applicationContext
            ).also { cachedGemma = it }
        }
        // Each cloud provider has its own endpoint/key/model settings. They used
        // to share one FREELLM_* triple, so selecting one provider could send
        // its model name to another provider's endpoint with the wrong key.
        // The legacy FREELLM_* values remain a fallback for OpenRouter only,
        // which is the tile existing installs were configured through.
        PROVIDER_OPENROUTER -> {
            // Use one coherent triple: the OpenRouter settings when its key is
            // configured, otherwise the legacy FREELLM settings existing
            // installs were set up with. Mixing endpoint from one with the
            // key/model from the other would break working setups.
            val openRouterKey = safeOrNull(BuildConfig.OPENROUTER_API_KEY)
            if (openRouterKey != null) {
                OpenRouterLlmProvider(
                    baseUrl = safeOrDefault(BuildConfig.OPENROUTER_BASE_URL, "https://openrouter.ai/api/v1"),
                    apiKey = openRouterKey,
                    model = safeOrDefault(BuildConfig.OPENROUTER_MODEL, "anthropic/claude-3-haiku")
                )
            } else {
                OpenRouterLlmProvider(
                    baseUrl = safe(BuildConfig.FREELLM_BASE_URL),
                    apiKey = safeOrNull(BuildConfig.FREELLM_API_KEY),
                    model = safeOrDefault(BuildConfig.FREELLM_MODEL, "anthropic/claude-3-haiku")
                )
            }
        }
        PROVIDER_HUGGINGFACE -> HuggingFaceLlmProvider(
            baseUrl = safe(BuildConfig.HUGGINGFACE_BASE_URL),
            apiKey = safeOrNull(BuildConfig.HUGGINGFACE_API_KEY),
            model = safeOrDefault(BuildConfig.HUGGINGFACE_MODEL, "meta-llama/Llama-3.2-1B-Instruct")
        )
        PROVIDER_TOGETHER -> TogetherLlmProvider(
            baseUrl = safe(BuildConfig.TOGETHER_BASE_URL),
            apiKey = safeOrNull(BuildConfig.TOGETHER_API_KEY),
            model = safeOrDefault(BuildConfig.TOGETHER_MODEL, "meta-llama/Llama-3.3-70B-Instruct-Turbo")
        )
        // Never silently substitute a cloud provider for an unknown id: that
        // would send lyrics off-device (and possibly bill the user) for a
        // provider they never selected. Fail loudly so the caller can surface
        // a "select a provider in Settings" error instead.
        else -> throw IllegalArgumentException(
            "Unknown LLM provider id: '$id'. Select a provider in Settings."
        )
    }

    /** Only the local backend is free of per-request API charges. */
    fun localProviders(): List<String> = listOf(PROVIDER_GEMINI_NANO, PROVIDER_GEMMA3_LOCAL)

    fun availableProviders(): List<LlmProvider> =
        listOf(create(PROVIDER_GEMINI_NANO), create(PROVIDER_GEMINI), create(PROVIDER_OPENROUTER))
            .filter { it.isAvailable() }

    private fun safe(v: String?): String = v?.trim().orEmpty()
    private fun safeOrNull(v: String?): String? = v?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("MY_") }
    private fun safeOrDefault(v: String?, default: String): String =
        v?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("MY_") } ?: default
}

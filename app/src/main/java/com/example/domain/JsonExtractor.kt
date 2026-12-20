package com.example.domain

/**
 * Extracts the first balanced JSON object from model output that may carry
 * markdown fences or explanatory text before/after the object. Returns null
 * when no complete object is present (e.g. a truncated response), so callers
 * can report that instead of a generic parse failure.
 */
object JsonExtractor {
    fun extractObject(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            when {
                escaped -> escaped = false
                inString && c == '\\' -> escaped = true
                c == '"' -> inString = !inString
                !inString && c == '{' -> depth++
                !inString && c == '}' -> {
                    depth--
                    if (depth == 0) return text.substring(start, i + 1)
                }
            }
        }
        return null
    }
}

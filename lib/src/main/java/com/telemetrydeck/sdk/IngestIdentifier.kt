package com.telemetrydeck.sdk

/**
 * Identifiers accepted by the ingest API: ASCII letters, digits, '.', '_' and '-'.
 */
internal object IngestIdentifier {
    fun isValid(value: String): Boolean = value.isNotEmpty() && value.all { isAllowed(it.code) }

    /**
     * Replaces every code point outside the allowed set with '_'.
     */
    fun sanitized(value: String): String = buildString {
        var index = 0
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            append(if (isAllowed(codePoint)) codePoint.toChar() else '_')
            index += Character.charCount(codePoint)
        }
    }

    private fun isAllowed(codePoint: Int): Boolean = when (codePoint) {
        in 'A'.code..'Z'.code, in 'a'.code..'z'.code, in '0'.code..'9'.code,
        '.'.code, '_'.code, '-'.code -> true
        else -> false
    }
}

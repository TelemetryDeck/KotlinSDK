package com.telemetrydeck.sdk

/**
 * Failure from the Ingestion API.
 */
internal sealed class TransmissionException(message: String) : Exception(message) {
    class Rejected(statusCode: Int) : TransmissionException("Signals rejected by server (HTTP $statusCode)")

    class Retryable(statusCode: Int, val retryAfter: Long?) :
        TransmissionException("Transmission failed with HTTP $statusCode")

    class Paused(remaining: Long) : TransmissionException("Transmission paused for $remaining more ms")

    companion object {
        private val rejectedStatusCodes = setOf(400, 401, 403, 404, 413, 422, 501, 505)

        fun fromResponse(statusCode: Int, retryAfterHeader: String?): TransmissionException? = when {
            statusCode in 200..299 -> null
            statusCode in rejectedStatusCodes -> Rejected(statusCode)
            else -> Retryable(statusCode, parseRetryAfter(retryAfterHeader))
        }

        private fun parseRetryAfter(header: String?): Long? =
            header?.trim()?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it > 0 }
                ?.let { (it * 1000).toLong() }
    }
}

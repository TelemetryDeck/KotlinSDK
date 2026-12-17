package com.telemetrydeck.sdk

/**
 * How often heartbeat signals are sent.
 */
enum class HeartbeatFrequency(internal val intervalMillis: Long) {
    MINUTE(60_000L),
}

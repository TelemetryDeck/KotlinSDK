package com.telemetrydeck.sdk.providers

import kotlin.time.Clock
import kotlin.time.Instant

/**
 * A [Clock] that returns [now] until it has been set again.
 */
internal class TestClock(var now: Instant) : Clock {
    override fun now(): Instant = now
}

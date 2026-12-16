package com.telemetrydeck.sdk

import android.content.Context

/**
 * Builds the manager and discards the signals it sends while starting, such as `TelemetryDeck.Session.started`.
 */
internal fun TelemetryDeck.Builder.buildDiscardingLaunchSignals(context: Context?): TelemetryDeck =
    build(context).also { it.cache?.empty() }

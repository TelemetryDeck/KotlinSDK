package com.telemetrydeck.sdk

import kotlinx.serialization.json.JsonElement

/**
 * For internal use.
 */
internal interface TelemetryDeckTypedProvider {
    fun enrichTyped(signalType: String, clientUser: String?): Map<String, JsonElement>
}

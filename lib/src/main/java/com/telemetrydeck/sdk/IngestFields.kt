package com.telemetrydeck.sdk

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Builds the flat JSON object sent to the v3 ingest API.
 */
internal fun Signal.toIngestFields(): JsonObject {
    val fields = mutableMapOf<String, JsonElement>()
    for ((key, value) in payload) {
        if (IngestIdentifier.isValid(key)) {
            fields[key] = value
        }
    }
    for ((key, value) in payload.entries.sortedBy { it.key }) {
        if (IngestIdentifier.isValid(key)) continue
        val ingestKey = IngestIdentifier.sanitized(key)
        if (ingestKey.isEmpty() || fields.containsKey(ingestKey)) continue
        fields[ingestKey] = value
    }
    fields.putOrRemove("type", IngestIdentifier.sanitized(type).takeIf { it.isNotEmpty() }?.let(::JsonPrimitive))
    fields["appID"] = JsonPrimitive(appID.toString())
    fields["clientUser"] = JsonPrimitive(clientUser)
    fields.putOrRemove("sessionID", sessionID?.let(::JsonPrimitive))
    fields["receivedAt"] = Json.encodeToJsonElement(DateSerializer, receivedAt)
    fields.putOrRemove("floatValue", floatValue?.takeIf { it.isFinite() }?.let(::JsonPrimitive))
    fields["isTestMode"] = JsonPrimitive(isTestMode)
    return JsonObject(fields)
}

private fun MutableMap<String, JsonElement>.putOrRemove(key: String, value: JsonElement?) {
    if (value == null) remove(key) else put(key, value)
}

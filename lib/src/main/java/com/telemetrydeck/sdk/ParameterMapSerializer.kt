package com.telemetrydeck.sdk

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Serialization for event parameters as a JSON object.
 *
 */
internal object ParameterMapSerializer : KSerializer<Map<String, Any>> {
    override val descriptor: SerialDescriptor = JsonObject.serializer().descriptor

    override fun serialize(encoder: Encoder, value: Map<String, Any>) {
        encoder.encodeSerializableValue(JsonObject.serializer(), JsonObject(value.toPayload(null)))
    }

    override fun deserialize(decoder: Decoder): Map<String, Any> {
        val payload = decoder.decodeSerializableValue(JsonObject.serializer())
        return payload.mapNotNull { (key, value) -> value.toParameterValue()?.let { key to it } }.toMap()
    }
}

private fun JsonElement.toParameterValue(): Any? = when (this) {
    is JsonNull -> null
    is JsonPrimitive -> if (isString) content else booleanOrNull ?: longOrNull ?: doubleOrNull ?: content
    is JsonArray -> mapNotNull { it.toParameterValue() }
    is JsonObject -> toString()
}

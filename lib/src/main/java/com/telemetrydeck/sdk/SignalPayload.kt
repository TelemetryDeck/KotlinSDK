package com.telemetrydeck.sdk

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.util.Date
import java.util.UUID
import kotlin.time.Instant

/**
 * Converts event parameters into the JSON values of an event payload.
 *
 */
internal fun Map<String, Any>.toPayload(logger: DebugLogger?): Map<String, JsonElement> {
    val payload = mutableMapOf<String, JsonElement>()
    for ((key, value) in this) {
        val element = payloadElement(key, value, logger) ?: continue
        payload[key] = element
    }
    return payload
}

private fun payloadElement(key: String, value: Any?, logger: DebugLogger?): JsonElement? = when (value) {
    null -> {
        logger?.error("Parameter '$key' contains a null value, omitting it")
        null
    }
    is String -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is Int -> JsonPrimitive(value)
    is Long -> JsonPrimitive(value)
    is Short -> JsonPrimitive(value)
    is Byte -> JsonPrimitive(value)
    is UInt -> JsonPrimitive(value.toLong())
    is ULong -> JsonPrimitive(minOf(value, Long.MAX_VALUE.toULong()).toLong())
    is UShort -> JsonPrimitive(value.toInt())
    is UByte -> JsonPrimitive(value.toInt())
    is Double -> finiteElement(key, value, logger)
    is Float -> finiteElement(key, value.toDouble(), logger)
    is UUID -> JsonPrimitive(value.toString().uppercase())
    is Instant -> JsonPrimitive(value.toIso8601String())
    is Date -> JsonPrimitive(Instant.fromEpochMilliseconds(value.time).toIso8601String())
    is Iterable<*> -> JsonArray(value.mapNotNull { payloadElement(key, it, logger) })
    is Array<*> -> payloadElement(key, value.asList(), logger)
    is IntArray -> payloadElement(key, value.asList(), logger)
    is LongArray -> payloadElement(key, value.asList(), logger)
    is ShortArray -> payloadElement(key, value.asList(), logger)
    is ByteArray -> payloadElement(key, value.asList(), logger)
    is DoubleArray -> payloadElement(key, value.asList(), logger)
    is FloatArray -> payloadElement(key, value.asList(), logger)
    is BooleanArray -> payloadElement(key, value.asList(), logger)
    else -> unsupportedElement(key, value, logger)
}

private fun unsupportedElement(key: String, value: Any, logger: DebugLogger?): JsonElement? {
    val string = try {
        value.toString()
    } catch (e: Exception) {
        logger?.error("Parameter '$key' of unsupported type ${value.javaClass.name} could not be converted to a string, omitting it: $e")
        return null
    }
    logger?.error("Parameter '$key' has unsupported type ${value.javaClass.name}, sending it as a string")
    return JsonPrimitive(string)
}

private fun finiteElement(key: String, value: Double, logger: DebugLogger?): JsonElement? {
    if (value.isFinite()) return JsonPrimitive(value)
    logger?.error("Parameter '$key' contains a non-finite number, omitting it")
    return null
}

private fun Instant.toIso8601String(): String = Instant.fromEpochSeconds(epochSeconds).toString()

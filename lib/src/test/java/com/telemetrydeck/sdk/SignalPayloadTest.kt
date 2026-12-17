package com.telemetrydeck.sdk

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date
import java.util.UUID
import kotlin.time.Instant

class SignalPayloadTest {

    private val errors = mutableListOf<String>()
    private val recordingLogger = object : DebugLogger {
        override fun error(message: String) {
            errors.add(message)
        }

        override fun debug(message: String) {}
        override fun configure(enabled: Boolean) {}
    }

    private fun convert(value: Any) = mapOf("key" to value).toPayload(recordingLogger)["key"]

    @Test
    fun strings_and_booleans_keep_their_type() {
        assertEquals(JsonPrimitive("value"), convert("value"))
        assertEquals(JsonPrimitive(true), convert(true))
        assertEquals(JsonPrimitive(false), convert(false))
        assertEquals(emptyList<String>(), errors)
    }

    @Test
    fun integer_types_become_json_integers() {
        assertEquals(JsonPrimitive(42), convert(42))
        assertEquals(JsonPrimitive(9_000_000_000L), convert(9_000_000_000L))
        assertEquals(JsonPrimitive(7), convert(7.toShort()))
        assertEquals(JsonPrimitive(-3), convert((-3).toByte()))
        assertEquals("42", convert(42).toString())
        assertEquals(emptyList<String>(), errors)
    }

    @Test
    fun unsigned_integer_types_become_json_integers() {
        assertEquals(JsonPrimitive(4_000_000_000L), convert(4_000_000_000u))
        assertEquals(JsonPrimitive(65_535), convert(UShort.MAX_VALUE))
        assertEquals(JsonPrimitive(255), convert(UByte.MAX_VALUE))
        assertEquals(JsonPrimitive(12L), convert(12uL))
        assertEquals(emptyList<String>(), errors)
    }

    @Test
    fun ulong_above_long_range_is_clamped() {
        assertEquals(JsonPrimitive(Long.MAX_VALUE), convert(ULong.MAX_VALUE))
    }

    @Test
    fun floating_point_types_become_json_numbers() {
        assertEquals(JsonPrimitive(3.25), convert(3.25))
        assertEquals(JsonPrimitive(1.5), convert(1.5f))
        assertEquals("3.25", convert(3.25).toString())
        assertEquals(emptyList<String>(), errors)
    }

    @Test
    fun non_finite_numbers_are_omitted_and_logged() {
        val payload = mapOf(
            "nan" to Double.NaN,
            "positiveInfinity" to Double.POSITIVE_INFINITY,
            "negativeInfinity" to Float.NEGATIVE_INFINITY,
            "finite" to 1.0,
        ).toPayload(recordingLogger)

        assertEquals(mapOf("finite" to JsonPrimitive(1.0)), payload)
        assertEquals(3, errors.size)
        assertTrue(errors.all { it.contains("non-finite") })
        assertTrue(errors.any { it.contains("'nan'") })
    }

    @Test
    fun non_finite_numbers_inside_arrays_are_omitted() {
        assertEquals(
            JsonArray(listOf(JsonPrimitive(1.0), JsonPrimitive(2.0))),
            convert(listOf(1.0, Double.NaN, 2.0))
        )
        assertEquals(1, errors.size)
    }

    @Test
    fun payload_with_non_finite_numbers_encodes_to_valid_json() {
        val signal = Signal(UUID.randomUUID(), "type", "user", mapOf("nan" to Double.NaN, "list" to doubleArrayOf(Double.POSITIVE_INFINITY)))

        val decoded = Json.decodeFromString<JsonObject>(Json.encodeToString(signal.toIngestFields()))

        assertFalse(decoded.containsKey("nan"))
        assertEquals(JsonArray(emptyList()), decoded["list"])
    }

    @Test
    fun uuid_becomes_string() {
        val uuid = UUID.fromString("32CB6574-6732-4238-879F-582FEBEB6536")
        assertEquals(JsonPrimitive("32CB6574-6732-4238-879F-582FEBEB6536"), convert(uuid))
    }

    @Test
    fun instant_becomes_iso8601_utc_string_without_fractional_seconds() {
        assertEquals(JsonPrimitive("2026-12-07T10:15:30Z"), convert(Instant.parse("2026-12-07T10:15:30Z")))
        assertEquals(JsonPrimitive("2026-12-07T10:15:30Z"), convert(Instant.parse("2026-12-07T10:15:30.999Z")))
        assertEquals(JsonPrimitive("2026-12-07T09:15:30Z"), convert(Instant.parse("2026-12-07T10:15:30+01:00")))
        assertEquals(JsonPrimitive("1969-12-31T23:59:59Z"), convert(Instant.fromEpochMilliseconds(-1)))
    }

    @Test
    fun date_becomes_iso8601_utc_string_without_fractional_seconds() {
        val date = Date(Instant.parse("2026-12-07T10:15:30.123Z").toEpochMilliseconds())
        assertEquals(JsonPrimitive("2026-12-07T10:15:30Z"), convert(date))
    }

    @Test
    fun lists_and_arrays_become_json_arrays() {
        val expected = JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2)))
        assertEquals(expected, convert(listOf(1, 2)))
        assertEquals(expected, convert(setOf(1, 2)))
        assertEquals(expected, convert(arrayOf(1, 2)))
        assertEquals(expected, convert(intArrayOf(1, 2)))
        assertEquals(JsonArray(listOf(JsonPrimitive(1L), JsonPrimitive(2L))), convert(longArrayOf(1, 2)))
        assertEquals(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2))), convert(shortArrayOf(1, 2)))
        assertEquals(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2))), convert(byteArrayOf(1, 2)))
        assertEquals(JsonArray(listOf(JsonPrimitive(1.5), JsonPrimitive(2.5))), convert(doubleArrayOf(1.5, 2.5)))
        assertEquals(JsonArray(listOf(JsonPrimitive(1.5), JsonPrimitive(2.5))), convert(floatArrayOf(1.5f, 2.5f)))
        assertEquals(JsonArray(listOf(JsonPrimitive(true), JsonPrimitive(false))), convert(booleanArrayOf(true, false)))
        assertEquals(JsonArray(emptyList()), convert(emptyList<String>()))
        assertEquals(emptyList<String>(), errors)
    }

    @Test
    fun mixed_and_nested_arrays_are_converted_recursively() {
        val uuid = UUID.fromString("32CB6574-6732-4238-879F-582FEBEB6536")
        val value = listOf(
            "a",
            1,
            true,
            listOf(2.5, arrayOf(uuid)),
            Instant.parse("2026-12-07T10:15:30Z"),
        )

        assertEquals(
            JsonArray(
                listOf(
                    JsonPrimitive("a"),
                    JsonPrimitive(1),
                    JsonPrimitive(true),
                    JsonArray(listOf(JsonPrimitive(2.5), JsonArray(listOf(JsonPrimitive("32CB6574-6732-4238-879F-582FEBEB6536"))))),
                    JsonPrimitive("2026-12-07T10:15:30Z"),
                )
            ),
            convert(value)
        )
        assertEquals(emptyList<String>(), errors)
    }

    @Test
    fun null_array_elements_are_omitted_and_logged() {
        assertEquals(JsonArray(listOf(JsonPrimitive("a"))), convert(listOf("a", null)))
        assertEquals(1, errors.size)
    }

    @Test
    fun unsupported_types_are_sent_as_strings_and_logged() {
        data class Custom(val name: String)

        assertEquals(JsonPrimitive("Custom(name=x)"), convert(Custom("x")))
        assertEquals(JsonPrimitive("c"), convert('c'))

        assertEquals(2, errors.size)
        assertTrue(errors[0].contains("'key'"))
        assertTrue(errors[0].contains("Custom"))
        assertTrue(errors[1].contains("java.lang.Character"))
    }

    @Test
    fun unsupported_types_whose_to_string_throws_are_omitted_and_logged() {
        val throwing = object {
            override fun toString(): String = throw IllegalStateException("broken")
        }

        val payload = mapOf("bad" to throwing, "list" to listOf("a", throwing), "ok" to "v").toPayload(recordingLogger)

        assertEquals(mapOf("list" to JsonArray(listOf(JsonPrimitive("a"))), "ok" to JsonPrimitive("v")), payload)
        assertEquals(2, errors.size)
        assertTrue(errors[0].contains("'bad'"))
    }

    @Test
    fun unsupported_types_inside_arrays_are_sent_as_strings() {
        assertEquals(JsonArray(listOf(JsonPrimitive("{a=1}"))), convert(listOf(mapOf("a" to 1))))
        assertEquals(1, errors.size)
    }

    @Test
    fun signal_constructor_converts_typed_payload() {
        val signal = Signal(UUID.randomUUID(), "type", "user", mapOf("count" to 3, "flag" to true, "name" to "x"))

        assertEquals(
            JsonObject(mapOf("count" to JsonPrimitive(3), "flag" to JsonPrimitive(true), "name" to JsonPrimitive("x"))),
            signal.payload
        )
    }
}

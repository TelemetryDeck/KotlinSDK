package com.telemetrydeck.sdk

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.UUID
import kotlin.time.Instant

class IngestFieldsTest {
    private val appID = UUID.fromString("32CB6574-6732-4238-879F-582FEBEB6536")
    private val receivedAt = Instant.parse("2026-03-04T05:06:07.089Z")

    @Test
    fun signal_is_flattened_with_payload_keys_at_top_level() {
        val nested = buildJsonObject { put("inner", 1) }
        val signal = Signal(
            receivedAt = receivedAt,
            appID = appID,
            clientUser = "hashed-user",
            sessionID = "session-1",
            type = "App.launched",
            payload = JsonObject(
                mapOf(
                    "TelemetryDeck.Device.platform" to JsonPrimitive("Android"),
                    "count" to JsonPrimitive(3),
                    "flag" to JsonPrimitive(true),
                    "nested" to nested,
                    "list" to JsonArray(listOf(JsonPrimitive("a"))),
                    "nothing" to JsonNull,
                )
            ),
            isTestMode = "true",
            floatValue = 1.5,
        )

        val expected = JsonObject(
            mapOf(
                "TelemetryDeck.Device.platform" to JsonPrimitive("Android"),
                "count" to JsonPrimitive(3),
                "flag" to JsonPrimitive(true),
                "nested" to nested,
                "list" to JsonArray(listOf(JsonPrimitive("a"))),
                "nothing" to JsonNull,
                "type" to JsonPrimitive("App.launched"),
                "appID" to JsonPrimitive("32cb6574-6732-4238-879f-582febeb6536"),
                "clientUser" to JsonPrimitive("hashed-user"),
                "sessionID" to JsonPrimitive("session-1"),
                "receivedAt" to JsonPrimitive("2026-03-04T05:06:07.089Z"),
                "floatValue" to JsonPrimitive(1.5),
                "isTestMode" to JsonPrimitive("true"),
            )
        )
        assertEquals(expected, signal.toIngestFields())
    }

    @Test
    fun invalid_keys_are_sanitized_without_overwriting_existing_keys() {
        val signal = Signal(
            appID = appID,
            clientUser = "user",
            type = "Screen viewed/Home",
            payload = JsonObject(
                mapOf(
                    "screen name" to JsonPrimitive("sanitized"),
                    "screen_name" to JsonPrimitive("valid"),
                    "a/b" to JsonPrimitive("second in sorted order"),
                    "a b" to JsonPrimitive("first in sorted order"),
                    "größe" to JsonPrimitive("non-ascii"),
                    "emoji😀" to JsonPrimitive("surrogate pair"),
                )
            ),
        )

        val fields = signal.toIngestFields()

        assertEquals(JsonPrimitive("valid"), fields["screen_name"])
        assertEquals(JsonPrimitive("first in sorted order"), fields["a_b"])
        assertEquals(JsonPrimitive("non-ascii"), fields["gr__e"])
        assertEquals(JsonPrimitive("surrogate pair"), fields["emoji_"])
        assertEquals(JsonPrimitive("Screen_viewed_Home"), fields["type"])
        assertFalse(fields.containsKey("screen name"))
        assertFalse(fields.containsKey("a/b"))
    }

    @Test
    fun signal_fields_win_over_payload_keys_and_missing_values_are_omitted() {
        val payload = JsonObject(
            listOf("type", "appID", "clientUser", "sessionID", "receivedAt", "floatValue", "isTestMode")
                .associateWith { JsonPrimitive("from payload") }
        )
        val signal = Signal(
            receivedAt = receivedAt,
            appID = appID,
            clientUser = "user",
            sessionID = null,
            type = "Signal.type",
            payload = payload,
            isTestMode = "false",
            floatValue = null,
        )

        val fields = signal.toIngestFields()

        assertEquals(
            setOf("type", "appID", "clientUser", "receivedAt", "isTestMode"),
            fields.keys
        )
        assertEquals(JsonPrimitive("Signal.type"), fields["type"])
        assertEquals(JsonPrimitive("user"), fields["clientUser"])
        assertEquals(JsonPrimitive("false"), fields["isTestMode"])

        for (nonFinite in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertFalse(signal.copy(floatValue = nonFinite).toIngestFields().containsKey("floatValue"))
        }
    }

    @Test
    fun empty_type_and_empty_payload_key_are_omitted() {
        val signal = Signal(
            appID = appID,
            clientUser = "user",
            type = "",
            payload = JsonObject(
                mapOf(
                    "type" to JsonPrimitive("from payload"),
                    "" to JsonPrimitive("empty key"),
                )
            ),
        )

        val fields = signal.toIngestFields()

        assertFalse(fields.containsKey("type"))
        assertFalse(fields.containsKey(""))
    }

    @Test
    fun cached_signal_format_is_unchanged() {
        val cachedJson = """{"receivedAt":"2026-03-04T05:06:07.089Z","appID":"32cb6574-6732-4238-879f-582febeb6536","clientUser":"user","sessionID":"session-1","type":"App.launched","payload":{"key":"value"},"isTestMode":"true","floatValue":2.0}"""

        val signal = Json.decodeFromString<Signal>(cachedJson)

        assertEquals(cachedJson, Json.encodeToString(signal))
        assertEquals(
            JsonObject(
                mapOf(
                    "key" to JsonPrimitive("value"),
                    "type" to JsonPrimitive("App.launched"),
                    "appID" to JsonPrimitive("32cb6574-6732-4238-879f-582febeb6536"),
                    "clientUser" to JsonPrimitive("user"),
                    "sessionID" to JsonPrimitive("session-1"),
                    "receivedAt" to JsonPrimitive("2026-03-04T05:06:07.089Z"),
                    "floatValue" to JsonPrimitive(2.0),
                    "isTestMode" to JsonPrimitive("true"),
                )
            ),
            signal.toIngestFields()
        )
    }
}

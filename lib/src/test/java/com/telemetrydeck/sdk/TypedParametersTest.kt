package com.telemetrydeck.sdk

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert
import org.junit.Rule
import org.junit.Test
import java.net.URL
import java.util.UUID
import kotlin.time.Instant

class TypedParametersTest {

    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val uuid = UUID.fromString("32CB6574-6732-4238-879F-582FEBEB6536")

    private val typedParams: Map<String, Any> = mapOf(
        "name" to "value",
        "count" to 3,
        "big" to 9_000_000_000L,
        "ratio" to 0.25,
        "enabled" to true,
        "id" to uuid,
        "at" to Instant.parse("2026-12-07T10:15:30.500Z"),
        "tags" to listOf("a", "b"),
    )

    private val expectedPayload: Map<String, JsonElement> = mapOf(
        "name" to JsonPrimitive("value"),
        "count" to JsonPrimitive(3),
        "big" to JsonPrimitive(9_000_000_000L),
        "ratio" to JsonPrimitive(0.25),
        "enabled" to JsonPrimitive(true),
        "id" to JsonPrimitive("32CB6574-6732-4238-879F-582FEBEB6536"),
        "at" to JsonPrimitive("2026-12-07T10:15:30Z"),
        "tags" to JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive("b"))),
    )

    private fun createManager(providers: List<TelemetryDeckProvider> = emptyList()) = TelemetryDeck(
        configuration = TelemetryManagerConfiguration("32CB6574-6732-4238-879F-582FEBEB6536", "test"),
        providers = providers
    ).also {
        it.cache = MemorySignalCache()
        providers.forEach { provider -> provider.register(null, it) }
    }

    private fun assertTypedPayload(signal: Signal?) {
        Assert.assertNotNull(signal)
        for ((key, value) in expectedPayload) {
            Assert.assertEquals("payload value for $key", value, signal?.payload?.get(key))
        }
        val json = Json.encodeToString(signal!!)
        Assert.assertTrue(json, json.contains("\"count\":3"))
        Assert.assertTrue(json, json.contains("\"big\":9000000000"))
        Assert.assertTrue(json, json.contains("\"ratio\":0.25"))
        Assert.assertTrue(json, json.contains("\"enabled\":true"))
        Assert.assertTrue(json, json.contains("\"name\":\"value\""))
        Assert.assertTrue(json, json.contains("\"at\":\"2026-12-07T10:15:30Z\""))
        Assert.assertTrue(json, json.contains("\"tags\":[\"a\",\"b\"]"))

        val ingestFields = Json.decodeFromString<JsonObject>(Json.encodeToString(signal.toIngestFields()))
        for ((key, value) in expectedPayload) {
            Assert.assertEquals("ingest value for $key", value, ingestFields[key])
        }
    }

    @Test
    fun signal_sends_typed_parameter_values() {
        val manager = createManager()

        manager.signal("App.typed", typedParams)

        assertTypedPayload(manager.cache?.empty()?.single())
    }

    @Test
    fun signal_with_customUserID_first_sends_typed_parameter_values() {
        val manager = createManager()

        manager.signal("App.typed", customUserID = "user", params = typedParams)

        assertTypedPayload(manager.cache?.empty()?.single())
    }

    @Test
    fun processSignal_sends_typed_parameter_values() {
        val manager = createManager()

        manager.processSignal("App.typed", typedParams)

        assertTypedPayload(manager.cache?.empty()?.single())
    }

    @Test
    fun send_transmits_typed_parameter_values() = runTest {
        val sentSignals = mutableListOf<Signal>()
        val manager = createManager()
        manager.telemetryClientFactory = object : TelemetryApiClientFactory {
            override fun create(apiBaseURL: URL, showDebugLogs: Boolean, namespace: String, logger: DebugLogger?) =
                object : TelemetryApiClient {
                    override suspend fun send(signals: List<Signal>) {
                        sentSignals.addAll(signals)
                    }

                    override fun getServiceUrl(): URL = apiBaseURL
                }
        }

        val result = manager.send("App.typed", additionalPayload = typedParams)

        Assert.assertTrue(result.isSuccess)
        assertTypedPayload(sentSignals.single())
    }

    @Test
    fun preset_merges_typed_user_parameters_with_sdk_parameters() {
        val manager = createManager()

        manager.coreFeatureUsed("search", mapOf("results" to 12, "TelemetryDeck.Activation.featureName" to 1))

        val signal = manager.cache?.empty()?.single()
        Assert.assertEquals(JsonPrimitive(12), signal?.payload?.get("results"))
        Assert.assertEquals(JsonPrimitive("search"), signal?.payload?.get("TelemetryDeck.Activation.featureName"))
    }

    @Test
    fun sdk_parameters_keep_their_types() {
        val manager = createManager()

        manager.referralSent(receiversCount = 3, kind = "email", params = mapOf("extra" to 1))

        val signal = manager.cache?.empty()?.single()
        Assert.assertEquals(JsonPrimitive(3), signal?.payload?.get("TelemetryDeck.Referral.receiversCount"))
        Assert.assertEquals(JsonPrimitive("email"), signal?.payload?.get("TelemetryDeck.Referral.kind"))
        Assert.assertEquals(JsonPrimitive(1), signal?.payload?.get("extra"))
    }

    @Test
    fun string_parameter_map_is_sent_as_strings() {
        val manager = createManager()
        val params: Map<String, String> = mapOf("count" to "3", "enabled" to "true")

        manager.signal("App.strings", params)

        val signal = manager.cache?.empty()?.single()
        Assert.assertEquals(JsonPrimitive("3"), signal?.payload?.get("count"))
        Assert.assertEquals(JsonPrimitive("true"), signal?.payload?.get("enabled"))
        Assert.assertTrue(Json.encodeToString(signal!!).contains("\"count\":\"3\""))
    }

    @Test
    fun providers_add_and_read_typed_values() {
        var observedLevel: Any? = null
        var observedFlag: Any? = null
        val writer = object : TestTelemetryDeckProvider() {
            override fun enrich(signalType: String, clientUser: String?, additionalPayload: Map<String, Any>): Map<String, Any> =
                additionalPayload + mapOf("level" to 7, "premium" to true, "scores" to listOf(1.5, 2.5))
        }
        val reader = object : TestTelemetryDeckProvider() {
            override fun enrich(signalType: String, clientUser: String?, additionalPayload: Map<String, Any>): Map<String, Any> {
                observedLevel = additionalPayload["level"]
                observedFlag = additionalPayload["flag"]
                return additionalPayload + ("doubleLevel" to (additionalPayload["level"] as Int) * 2)
            }
        }
        val manager = createManager(listOf(writer, reader))

        manager.signal("App.typed", mapOf("flag" to false))

        Assert.assertEquals(7, observedLevel)
        Assert.assertEquals(false, observedFlag)
        val payload = manager.cache?.empty()?.single()?.payload
        Assert.assertEquals(JsonPrimitive(7), payload?.get("level"))
        Assert.assertEquals(JsonPrimitive(true), payload?.get("premium"))
        Assert.assertEquals(JsonArray(listOf(JsonPrimitive(1.5), JsonPrimitive(2.5))), payload?.get("scores"))
        Assert.assertEquals(JsonPrimitive(14), payload?.get("doubleLevel"))
        Assert.assertEquals(JsonPrimitive(false), payload?.get("flag"))
    }

    @Test
    fun transform_receives_typed_values() {
        var observed: Any? = null
        val provider = object : TestTelemetryDeckProvider() {
            override fun transform(signalTransform: SignalTransform): SignalTransform {
                observed = signalTransform.additionalPayload["count"]
                return signalTransform.copy(additionalPayload = signalTransform.additionalPayload + ("transformed" to 1.5))
            }
        }
        val manager = createManager(listOf(provider))

        manager.signal("App.typed", mapOf("count" to 3))

        Assert.assertEquals(3, observed)
        val payload = manager.cache?.empty()?.single()?.payload
        Assert.assertEquals(JsonPrimitive(1.5), payload?.get("transformed"))
    }

    @Test
    fun unsupported_value_is_logged_and_sent_as_string() {
        val errors = mutableListOf<String>()
        val manager = createManager()
        manager.logger = object : DebugLogger {
            override fun error(message: String) {
                errors.add(message)
            }

            override fun debug(message: String) {}
            override fun configure(enabled: Boolean) {}
        }

        manager.signal("App.typed", mapOf("url" to URL("https://example.com"), "nan" to Double.NaN))

        val payload = manager.cache?.empty()?.single()?.payload
        Assert.assertEquals(JsonPrimitive("https://example.com"), payload?.get("url"))
        Assert.assertFalse(payload!!.containsKey("nan"))
        Assert.assertTrue(errors.any { it.contains("'url'") && it.contains("java.net.URL") })
        Assert.assertTrue(errors.any { it.contains("'nan'") })
        Assert.assertEquals(payload, Json.decodeFromString<JsonObject>(Json.encodeToString(payload)))
    }
}

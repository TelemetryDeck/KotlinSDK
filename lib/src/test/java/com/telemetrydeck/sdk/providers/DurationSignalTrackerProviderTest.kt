package com.telemetrydeck.sdk.providers

import com.telemetrydeck.sdk.InMemoryStorage
import com.telemetrydeck.sdk.TelemetryDeck
import com.telemetrydeck.sdk.signals.Signal
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.junit.Assert
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DurationSignalTrackerProviderTest {

    private val storage = InMemoryStorage()

    private fun buildManager(): TelemetryDeck = TelemetryDeck.Builder()
        .appID("32CB6574-6732-4238-879F-582FEBEB6536")
        .namespace("test")
        .storage(storage)
        .build(RuntimeEnvironment.getApplication())

    @Test
    fun duration_signal_sends_typed_start_and_stop_parameters() {
        val manager = buildManager()

        manager.startDurationSignal("Wizard.completed", mapOf("step" to 1, "premium" to true, "source" to "home"))
        manager.stopAndSendDurationSignal("Wizard.completed", mapOf("ratio" to 0.5, "tags" to listOf("a"), "step" to 4))

        val payload = manager.cache?.empty()?.single { it.type == "Wizard.completed" }?.payload
        Assert.assertEquals(JsonPrimitive(4), payload?.get("step"))
        Assert.assertEquals(JsonPrimitive(true), payload?.get("premium"))
        Assert.assertEquals(JsonPrimitive("home"), payload?.get("source"))
        Assert.assertEquals(JsonPrimitive(0.5), payload?.get("ratio"))
        Assert.assertEquals(JsonArray(listOf(JsonPrimitive("a"))), payload?.get("tags"))
        Assert.assertTrue(payload?.get(Signal.DurationInSeconds.signalName)?.let { it is JsonPrimitive && !it.isString && it.doubleOrNull != null } == true)
    }

    @Test
    fun typed_start_parameters_survive_persisted_state() {
        val manager = buildManager()
        val start = Instant.parse("2026-12-07T10:00:00Z")
        val tracker = manager.providers.filterIsInstance<DurationSignalTrackerProvider>().single()
        tracker.startTracking(
            "Wizard.completed",
            mapOf(
                "count" to 3,
                "ratio" to 0.25,
                "enabled" to true,
                "name" to "value",
                "tags" to listOf(1, 2),
                "at" to Instant.parse("2026-12-07T09:00:00Z"),
            ),
            includeBackgroundTime = true,
            now = start
        )
        tracker.handleOnBackground(start + 1.seconds)

        val restored = DurationSignalTrackerProvider()
        restored.register(null, manager)
        val params = restored.stopTracking("Wizard.completed", mapOf("stop" to 2), now = start + 10.seconds)

        Assert.assertEquals(3L, params?.get("count"))
        Assert.assertEquals(0.25, params?.get("ratio"))
        Assert.assertEquals(true, params?.get("enabled"))
        Assert.assertEquals("value", params?.get("name"))
        Assert.assertEquals(listOf(1L, 2L), params?.get("tags"))
        Assert.assertEquals("2026-12-07T09:00:00Z", params?.get("at"))
        Assert.assertEquals(2, params?.get("stop"))
        Assert.assertEquals(10.0, params?.get(Signal.DurationInSeconds.signalName))
        restored.stop()
    }

    @Test
    fun string_start_parameters_from_earlier_version_are_restored() {
        storage.write(
            "telemetrydeckduration",
            "{\"signals\":{\"mySignal\":{\"startTime\":\"2026-12-07T10:00:00.000Z\",\"parameters\":{\"key\":\"value\"},\"includeBackgroundTime\":true}}}"
        )
        val manager = buildManager()
        val tracker = manager.providers.filterIsInstance<DurationSignalTrackerProvider>().single()

        val params = tracker.stopTracking("mySignal", emptyMap(), now = Instant.parse("2026-12-07T10:00:05Z"))

        Assert.assertEquals("value", params?.get("key"))
        Assert.assertEquals(5.0, params?.get(Signal.DurationInSeconds.signalName))
    }

    @Test
    fun duration_is_floored_to_milliseconds_and_sent_as_a_number() {
        val manager = buildManager()
        val start = Instant.parse("2026-12-07T10:00:00Z")
        val tracker = manager.providers.filterIsInstance<DurationSignalTrackerProvider>().single()
        tracker.startTracking("Wizard.completed", emptyMap(), includeBackgroundTime = true, now = start)

        val params = tracker.stopTracking("Wizard.completed", emptyMap(), now = start + 3.2109.seconds)

        Assert.assertEquals(3.21, params?.get(Signal.DurationInSeconds.signalName))
    }

    @Test
    fun duration_is_locale_independent_under_a_comma_decimal_default_locale() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val manager = buildManager()
            val start = Instant.parse("2026-12-07T10:00:00Z")
            val tracker = manager.providers.filterIsInstance<DurationSignalTrackerProvider>().single()
            tracker.startTracking("Wizard.completed", emptyMap(), includeBackgroundTime = true, now = start)
            val params = tracker.stopTracking("Wizard.completed", emptyMap(), now = start + 3.21.seconds)
            manager.processSignal("Wizard.completed", params = params ?: emptyMap())

            val payload = manager.cache?.empty()?.single { it.type == "Wizard.completed" }?.payload
            val duration = payload?.get(Signal.DurationInSeconds.signalName) as? JsonPrimitive
            Assert.assertNotNull(duration)
            Assert.assertFalse(duration!!.isString)
            Assert.assertEquals("3.21", duration.content)
            Assert.assertTrue(Json.encodeToString(payload).contains("\"${Signal.DurationInSeconds.signalName}\":3.21"))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }
}

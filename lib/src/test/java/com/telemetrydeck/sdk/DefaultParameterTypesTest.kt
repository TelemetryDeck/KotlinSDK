package com.telemetrydeck.sdk

import android.os.Looper
import android.view.Display
import com.telemetrydeck.sdk.params.Calendar
import com.telemetrydeck.sdk.params.Device
import com.telemetrydeck.sdk.params.Referral
import com.telemetrydeck.sdk.params.Retention
import com.telemetrydeck.sdk.params.Screens
import com.telemetrydeck.sdk.providers.SessionTrackingSignalProvider
import com.telemetrydeck.sdk.providers.TestClock
import com.telemetrydeck.sdk.signals.Signal as SignalName
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import org.junit.Assert
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DefaultParameterTypesTest {

    private val storage = InMemoryStorage()

    private fun buildManager(clock: Clock = Clock.System): TelemetryDeck = TelemetryDeck.Builder()
        .appID("32CB6574-6732-4238-879F-582FEBEB6536")
        .namespace("test")
        .storage(storage)
        .sessionProvider(SessionTrackingSignalProvider(clock))
        .build(RuntimeEnvironment.getApplication())

    private fun sendAndReadPayload(manager: TelemetryDeck, signalType: String = "Test.signal"): Map<String, JsonElement> {
        manager.signal(signalType, floatValue = null)
        val signal = manager.cache?.empty()?.last { it.type == signalType }
        Assert.assertNotNull(signal)
        return signal!!.payload
    }

    private fun assertInteger(payload: Map<String, JsonElement>, key: String) {
        val value = payload[key] as? JsonPrimitive
        Assert.assertNotNull("$key is missing", value)
        Assert.assertFalse("$key must not be a string", value!!.isString)
        Assert.assertNotNull("$key must be an integer", value.longOrNull)
    }

    @Test
    fun calendar_parameters_are_integers_and_isWeekend_is_a_boolean() {
        val payload = sendAndReadPayload(buildManager())

        for (key in listOf(
            Calendar.DayOfMonth, Calendar.DayOfWeek, Calendar.DayOfYear, Calendar.WeekOfYear,
            Calendar.MonthOfYear, Calendar.QuarterOfYear, Calendar.HourOfDay,
        )) {
            assertInteger(payload, key.paramName)
        }
        val isWeekend = payload[Calendar.IsWeekend.paramName] as? JsonPrimitive
        Assert.assertNotNull(isWeekend)
        Assert.assertFalse(isWeekend!!.isString)
        Assert.assertNotNull(isWeekend.booleanOrNull)
    }

    @Test
    fun retention_parameters_are_integers() {
        val firstStart = Instant.parse("2026-12-06T08:00:00Z")
        val secondStart = Instant.parse("2026-12-07T08:00:00Z")
        storage.write(
            "telemetrydeckstracking",
            Json.encodeToString(
                SessionTrackingSignalProvider.TrackingState(
                    sessions = listOf(
                        SessionTrackingSignalProvider.StoredSession(null, firstStart, firstStart + 1.hours, 1_800_900),
                        SessionTrackingSignalProvider.StoredSession(null, secondStart, null, 600_000),
                    ),
                    distinctDays = listOf("2026-12-06", "2026-12-07"),
                    lifetimeSessionsCount = 2,
                    lastEnteredBackground = secondStart + 10.minutes,
                )
            )
        )
        val manager = buildManager(TestClock(secondStart + 1.hours))
        val sessionProvider = manager.sessionManager as SessionTrackingSignalProvider
        sessionProvider.handleOnForeground(secondStart + 1.hours)

        val payload = sendAndReadPayload(manager)

        for (key in Retention.entries) {
            assertInteger(payload, key.paramName)
        }
        Assert.assertEquals(JsonPrimitive(3), payload[Retention.TotalSessionsCount.paramName])
        Assert.assertEquals(JsonPrimitive(600), payload[Retention.PreviousSessionSeconds.paramName])
        Assert.assertEquals(JsonPrimitive(1200), payload[Retention.AverageSessionSeconds.paramName])
    }

    @Test
    fun referral_counts_and_ratings_are_integers() {
        val manager = buildManager()

        manager.referralSent(receiversCount = 3)
        manager.userRatingSubmitted(rating = 8)

        val signals = manager.cache?.empty().orEmpty()
        val sent = signals.single { it.type == "TelemetryDeck.Referral.sent" }.payload
        val rating = signals.single { it.type == "TelemetryDeck.Referral.userRatingSubmitted" }.payload
        assertInteger(sent, Referral.ReceiversCount.paramName)
        assertInteger(rating, Referral.RatingValue.paramName)
        Assert.assertEquals(JsonPrimitive(3), sent[Referral.ReceiversCount.paramName])
        Assert.assertEquals(JsonPrimitive(8), rating[Referral.RatingValue.paramName])
    }

    @Test
    fun duration_is_a_double() {
        val manager = buildManager()

        manager.startDurationSignal("Wizard.completed")
        manager.stopAndSendDurationSignal("Wizard.completed")

        val payload = manager.cache?.empty()?.single { it.type == "Wizard.completed" }?.payload
        val duration = payload?.get(SignalName.DurationInSeconds.signalName) as? JsonPrimitive
        Assert.assertNotNull(duration)
        Assert.assertFalse(duration!!.isString)
        Assert.assertNotNull(duration.doubleOrNull)
    }

    private fun assertScreenResolutionMatchesPrimaryDisplay(payload: Map<String, JsonElement>) {
        for ((key, primaryKey) in listOf(
            Device.ScreenWidth to Screens.PrimaryWidth,
            Device.ScreenHeight to Screens.PrimaryHeight,
        )) {
            val value = payload[key.paramName] as? JsonPrimitive
            val primary = payload[primaryKey.paramName] as? JsonPrimitive
            Assert.assertNotNull("${key.paramName} is missing", value)
            Assert.assertNotNull("${primaryKey.paramName} is missing", primary)
            Assert.assertFalse("${key.paramName} must not be a string", value!!.isString)
            Assert.assertEquals(JsonPrimitive(primary!!.long.toDouble()), value)
        }
    }

    @Test
    fun screen_resolution_is_a_double_in_physical_pixels() {
        assertScreenResolutionMatchesPrimaryDisplay(sendAndReadPayload(buildManager()))
    }

    @Test
    fun screen_resolution_is_the_primary_display_mode_size_when_app_metrics_differ() {
        ShadowDisplayManager.changeDisplay(Display.DEFAULT_DISPLAY, "w400dp-h800dp-xhdpi")
        shadowOf(Looper.getMainLooper()).idle()
        val metrics = RuntimeEnvironment.getApplication().resources.displayMetrics
        Assert.assertNotEquals(800, metrics.widthPixels)

        val payload = sendAndReadPayload(buildManager())

        assertScreenResolutionMatchesPrimaryDisplay(payload)
        Assert.assertEquals(JsonPrimitive(800.0), payload[Device.ScreenWidth.paramName])
        Assert.assertEquals(JsonPrimitive(1600.0), payload[Device.ScreenHeight.paramName])
    }
}

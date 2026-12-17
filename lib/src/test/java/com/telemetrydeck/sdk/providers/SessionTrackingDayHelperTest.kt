package com.telemetrydeck.sdk.providers

import com.telemetrydeck.sdk.InMemoryStorage
import com.telemetrydeck.sdk.TelemetryDeck
import com.telemetrydeck.sdk.params.Acquisition
import com.telemetrydeck.sdk.params.Retention
import com.telemetrydeck.sdk.signals.Acquisition as AcquisitionSignal
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SessionTrackingDayHelperTest {

    private fun stateFile(): File {
        val context = RuntimeEnvironment.getApplication()
        return File(context.filesDir, "telemetrydeckstracking")
    }

    private fun createSut(
        launchedAt: Instant,
        state: SessionTrackingSignalProvider.TrackingState? = null
    ): SessionTrackingSignalProvider {
        val file = stateFile()
        if (file.exists()) {
            file.delete()
        }
        if (state != null) {
            prepareState(state)
        }
        val manager = TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .sessionProvider(SessionTrackingSignalProvider(TestClock(launchedAt)))
            .build(RuntimeEnvironment.getApplication())
        return manager.sessionManager as SessionTrackingSignalProvider
    }

    private fun prepareState(state: SessionTrackingSignalProvider.TrackingState) {
        stateFile().writeText(Json.encodeToString(state))
    }

    private fun readDistinctDays(): List<String> {
        val state = Json.decodeFromString<SessionTrackingSignalProvider.TrackingState>(stateFile().readText())
        return state.distinctDays
    }

    @Test
    fun dayString_matches_a_reference_utc_simpleDateFormat_across_instants_and_timezones() {
        val originalTimeZone = TimeZone.getDefault()
        try {
            val instants = listOf(
                Instant.parse("2025-01-15T09:30:00.000Z"),
                Instant.parse("2025-06-30T23:59:59.000Z"),
                Instant.parse("2025-12-31T00:00:01.000Z"),
            )
            val zoneIDs = listOf("UTC", "Europe/Brussels", "Pacific/Kiritimati")

            for (zoneID in zoneIDs) {
                TimeZone.setDefault(TimeZone.getTimeZone(zoneID))
                for (instant in instants) {
                    val referenceFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                    referenceFormat.timeZone = TimeZone.getTimeZone("UTC")
                    val expected = referenceFormat.format(Date(instant.toEpochMilliseconds()))

                    val sut = createSut(instant)
                    sut.handleOnForeground(instant)

                    val distinctDays = readDistinctDays()
                    assertTrue(
                        "zone=$zoneID instant=$instant expected day $expected in $distinctDays",
                        distinctDays.contains(expected)
                    )
                }
            }
        } finally {
            TimeZone.setDefault(originalTimeZone)
        }
    }

    @Test
    fun corrupt_distinctDays_entry_is_dropped_without_losing_the_valid_entries() {
        val originalTimeZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

            // restores the fixture below and adds today (2025-01-15) as a fourth, valid entry
            val sut = createSut(
                Instant.parse("2025-01-15T00:00:00.000Z"),
                SessionTrackingSignalProvider.TrackingState(
                    sessions = emptyList(),
                    distinctDays = listOf("2025-01-10", "not-a-valid-day", "2025-01-11"),
                    lifetimeSessionsCount = 2,
                )
            )
            sut.handleOnForeground(Instant.parse("2025-01-15T00:00:00.000Z"))

            val attributes = sut.enrichInternal(
                "signal1",
                "clientUser",
                emptyMap(),
                Instant.parse("2025-01-15T00:01:00.000Z")
            )

            // all four raw entries are counted, including the corrupt one...
            assertEquals(4, attributes[Retention.DistinctDaysUsed.paramName])
            // ...but only the three that parse successfully count toward the last-30-days window
            assertEquals(3, attributes[Retention.DistinctDaysUsedLastMonth.paramName])
        } finally {
            TimeZone.setDefault(originalTimeZone)
        }
    }

    @Test
    fun firstSessionDate_and_distinct_days_use_the_utc_date_ahead_of_utc() {
        val originalTimeZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"))

            val now = Instant.parse("2025-01-15T12:00:00.000Z")
            val sut = createSut(now)
            sut.handleOnForeground(now)

            val attributes = sut.enrichInternal("signal1", "clientUser", emptyMap(), now)

            assertEquals("2025-01-15", attributes[Acquisition.FirstSessionDate.paramName])
            assertEquals(listOf("2025-01-15"), readDistinctDays())
        } finally {
            TimeZone.setDefault(originalTimeZone)
        }
    }

    @Test
    fun firstSessionDate_and_distinct_days_use_the_utc_date_behind_utc() {
        val originalTimeZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Pago_Pago"))

            val now = Instant.parse("2025-01-15T05:00:00.000Z")
            val manager = TelemetryDeck.Builder()
                .appID("32CB6574-6732-4238-879F-582FEBEB6536")
                .namespace("test")
                .storage(InMemoryStorage())
                .sessionProvider(SessionTrackingSignalProvider(TestClock(now)))
                .build(RuntimeEnvironment.getApplication())
            val sut = manager.sessionManager as SessionTrackingSignalProvider
            sut.handleOnForeground(now)

            val attributes = sut.enrichInternal("signal1", "clientUser", emptyMap(), now)
            val newInstallSignal = manager.cache?.empty().orEmpty()
                .single { it.type == AcquisitionSignal.NewInstallDetected.signalName }

            assertEquals("2025-01-15", attributes[Acquisition.FirstSessionDate.paramName])
            assertEquals(1, attributes[Retention.DistinctDaysUsed.paramName])
            assertEquals(JsonPrimitive("2025-01-15"), newInstallSignal.payload[Acquisition.FirstSessionDate.paramName])
        } finally {
            TimeZone.setDefault(originalTimeZone)
        }
    }

    @Test
    fun distinct_days_used_last_month_compares_utc_day_starts() {
        val originalTimeZone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Pago_Pago"))

            val now = Instant.parse("2025-03-17T05:00:00.000Z")
            val sut = createSut(
                now,
                SessionTrackingSignalProvider.TrackingState(
                    sessions = emptyList(),
                    distinctDays = listOf("2025-02-15"),
                    lifetimeSessionsCount = 1,
                )
            )
            sut.handleOnForeground(now)

            val attributes = sut.enrichInternal("signal1", "clientUser", emptyMap(), now)

            assertEquals(listOf("2025-02-15", "2025-03-17"), readDistinctDays())
            assertEquals(1, attributes[Retention.DistinctDaysUsedLastMonth.paramName])
        } finally {
            TimeZone.setDefault(originalTimeZone)
        }
    }
}

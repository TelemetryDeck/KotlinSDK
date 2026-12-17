package com.telemetrydeck.sdk.providers

import com.telemetrydeck.sdk.InMemoryStorage
import com.telemetrydeck.sdk.TelemetryDeck
import com.telemetrydeck.sdk.params.Retention
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SessionTrackingDurationTest {

    private val storage = InMemoryStorage()

    private fun createSut(clock: Clock): SessionTrackingSignalProvider {
        val manager = TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .storage(storage)
            .sessionProvider(SessionTrackingSignalProvider(clock))
            .build(RuntimeEnvironment.getApplication())
        return manager.sessionManager as SessionTrackingSignalProvider
    }

    private fun createSut(launchedAt: String): SessionTrackingSignalProvider =
        createSut(TestClock(Instant.parse(launchedAt)))

    private fun SessionTrackingSignalProvider.metadata(now: String): Map<String, Any> =
        enrichInternal("signal", null, emptyMap(), Instant.parse(now))

    private fun readState(): SessionTrackingSignalProvider.TrackingState =
        Json.decodeFromString(storage.read("telemetrydeckstracking")!!)

    @Test
    fun first_session_reports_neither_previous_nor_average() {
        val sut = createSut("2025-02-24T10:00:00Z")
        sut.handleOnForeground(Instant.parse("2025-02-24T10:00:00Z"))

        var attributes = sut.metadata("2025-02-24T10:30:00Z")
        assertFalse(attributes.containsKey(Retention.PreviousSessionSeconds.paramName))
        assertFalse(attributes.containsKey(Retention.AverageSessionSeconds.paramName))

        sut.handleOnBackground(Instant.parse("2025-02-24T11:00:00Z"))
        sut.handleOnForeground(Instant.parse("2025-02-24T11:04:00Z"))

        attributes = sut.metadata("2025-02-24T11:05:00Z")
        assertFalse(attributes.containsKey(Retention.PreviousSessionSeconds.paramName))
        assertFalse(attributes.containsKey(Retention.AverageSessionSeconds.paramName))
        assertEquals(3_600_000L, readState().sessions.single().durationMillis)
    }

    @Test
    fun duration_persisted_on_background_is_restored_by_a_new_process() {
        val first = createSut("2025-02-24T10:00:00Z")
        first.handleOnForeground(Instant.parse("2025-02-24T10:00:00Z"))
        first.handleOnBackground(Instant.parse("2025-02-24T10:10:00Z"))

        val second = createSut("2025-02-24T12:00:00Z")
        second.handleOnForeground(Instant.parse("2025-02-24T12:00:00Z"))

        val attributes = second.metadata("2025-02-24T12:00:01Z")
        assertEquals(600L, attributes[Retention.PreviousSessionSeconds.paramName])
        assertEquals(600, attributes[Retention.AverageSessionSeconds.paramName])
        assertEquals(2, readState().sessions.size)
    }

    @Test
    fun explicit_new_session_in_the_foreground_includes_the_running_foreground_time() {
        val clock = TestClock(Instant.parse("2025-02-24T10:00:00Z"))
        val sut = createSut(clock)
        sut.handleOnForeground(Instant.parse("2025-02-24T10:00:00Z"))
        sut.handleOnBackground(Instant.parse("2025-02-24T10:01:00Z"))
        sut.handleOnForeground(Instant.parse("2025-02-24T10:02:00Z"))
        clock.now = Instant.parse("2025-02-24T10:08:00Z")
        sut.startNewSession(UUID.randomUUID())

        var attributes = sut.metadata("2025-02-24T10:08:01Z")
        assertEquals(420L, attributes[Retention.PreviousSessionSeconds.paramName])
        assertEquals(420, attributes[Retention.AverageSessionSeconds.paramName])

        sut.handleOnBackground(Instant.parse("2025-02-24T10:09:00Z"))
        sut.handleOnForeground(Instant.parse("2025-02-24T20:00:00Z"))

        attributes = sut.metadata("2025-02-24T20:00:01Z")
        assertEquals(60L, attributes[Retention.PreviousSessionSeconds.paramName])
        assertEquals(240, attributes[Retention.AverageSessionSeconds.paramName])
    }

    @Test
    fun explicit_new_session_in_the_background_keeps_the_persisted_duration() {
        val clock = TestClock(Instant.parse("2025-02-24T10:00:00Z"))
        val sut = createSut(clock)
        sut.handleOnForeground(Instant.parse("2025-02-24T10:00:00Z"))
        sut.handleOnBackground(Instant.parse("2025-02-24T10:01:00Z"))
        clock.now = Instant.parse("2025-02-24T10:03:00Z")
        sut.startNewSession(UUID.randomUUID())
        sut.handleOnForeground(Instant.parse("2025-02-24T10:04:00Z"))

        val attributes = sut.metadata("2025-02-24T10:05:00Z")
        assertEquals(60L, attributes[Retention.PreviousSessionSeconds.paramName])
        assertEquals(2, readState().sessions.size)
    }

    @Test
    fun stop_followed_by_start_includes_the_foreground_time_up_to_stop() {
        val first = createSut("2025-02-24T10:00:00Z")
        first.handleOnForeground(Instant.parse("2025-02-24T10:00:00Z"))
        first.handleOnStop(Instant.parse("2025-02-24T10:15:00Z"))

        val second = createSut("2025-02-24T10:15:01Z")
        second.handleOnForeground(Instant.parse("2025-02-24T10:15:01Z"))

        val attributes = second.metadata("2025-02-24T10:15:02Z")
        assertEquals(900L, attributes[Retention.PreviousSessionSeconds.paramName])
        assertEquals(900, attributes[Retention.AverageSessionSeconds.paramName])
    }

    @Test
    fun stop_off_the_main_thread_saves_the_foreground_time() {
        val sut = createSut(Clock.System)
        sut.handleOnForeground(Clock.System.now() - 10.minutes)

        val worker = Thread { sut.stop() }
        worker.start()
        worker.join()

        assertTrue(readState().sessions.single().durationMillis >= 600_000L)
    }

    @Test
    fun foreground_time_is_lost_when_the_process_dies_in_the_foreground() {
        val first = createSut("2025-02-24T10:00:00Z")
        first.handleOnForeground(Instant.parse("2025-02-24T10:00:00Z"))

        val second = createSut("2025-02-24T10:30:00Z")
        second.handleOnForeground(Instant.parse("2025-02-24T10:30:00Z"))

        val state = readState()
        assertEquals(2, state.sessions.size)
        assertEquals(0L, state.sessions.first().durationMillis)
        assertEquals(0L, second.metadata("2025-02-24T10:30:01Z")[Retention.PreviousSessionSeconds.paramName])
    }

    @Test
    fun clock_moving_backwards_adds_no_foreground_time() {
        val sut = createSut("2025-02-24T10:00:00Z")
        sut.handleOnForeground(Instant.parse("2025-02-24T10:00:00Z"))
        sut.handleOnBackground(Instant.parse("2025-02-24T09:59:00Z"))

        assertEquals(0L, readState().sessions.single().durationMillis)
    }

    @Test
    fun session_rotates_only_after_more_than_5_minutes_in_the_background() {
        val sut = createSut("2025-02-24T10:00:00Z")
        sut.handleOnForeground(Instant.parse("2025-02-24T10:00:00Z"))
        sut.handleOnBackground(Instant.parse("2025-02-24T10:05:00Z"))
        sut.handleOnForeground(Instant.parse("2025-02-24T10:10:00Z"))
        assertEquals(1, readState().sessions.size)

        sut.handleOnBackground(Instant.parse("2025-02-24T10:11:00Z"))
        sut.handleOnForeground(Instant.parse("2025-02-24T10:16:01Z"))

        val state = readState()
        assertEquals(2, state.sessions.size)
        assertEquals(Instant.parse("2025-02-24T10:16:01Z"), state.sessions.first().ended)
        assertEquals(360_000L, state.sessions.first().durationMillis)
        assertNull(state.sessions.last().ended)
        assertEquals(360L, sut.metadata("2025-02-24T10:16:02Z")[Retention.PreviousSessionSeconds.paramName])
    }

    @Test
    fun average_covers_all_completed_sessions_and_previous_the_latest_one() {
        val sut = createSut("2025-02-24T10:00:00Z")
        sut.handleOnForeground(Instant.parse("2025-02-24T10:00:00Z"))
        sut.handleOnBackground(Instant.parse("2025-02-24T10:01:00Z"))
        sut.handleOnForeground(Instant.parse("2025-02-24T11:00:00Z"))
        sut.handleOnBackground(Instant.parse("2025-02-24T11:02:00Z"))
        sut.handleOnForeground(Instant.parse("2025-02-24T12:00:00Z"))

        val attributes = sut.metadata("2025-02-24T12:00:01Z")
        assertEquals(120L, attributes[Retention.PreviousSessionSeconds.paramName])
        assertEquals(90, attributes[Retention.AverageSessionSeconds.paramName])
        assertEquals(3L, attributes[Retention.TotalSessionsCount.paramName])
    }

    @Test
    fun state_written_by_an_earlier_version_still_loads() {
        storage.write(
            "telemetrydeckstracking",
            """
            {
              "sessions": [
                {
                  "firstStart": "2025-02-22T10:00:00.000Z",
                  "ended": "2025-02-22T11:05:01.000Z",
                  "durationMillis": 3901000
                },
                {
                  "firstStart": "2025-02-23T10:00:00.000Z",
                  "ended": null,
                  "durationMillis": 0
                }
              ],
              "distinctDays": ["2025-02-22", "2025-02-23"],
              "lifetimeSessionsCount": 2,
              "lastEnteredBackground": "2025-02-23T11:00:00.000Z"
            }
            """.trimIndent()
        )
        val sut = createSut("2025-02-24T10:00:00Z")
        sut.handleOnForeground(Instant.parse("2025-02-24T10:00:00Z"))

        val state = readState()
        assertEquals(3, state.sessions.size)
        assertEquals(Instant.parse("2025-02-22T11:05:01Z"), state.sessions[0].ended)
        assertEquals(3_901_000L, state.sessions[0].durationMillis)
        assertNotNull(state.sessions[1].id)
        assertEquals(Instant.parse("2025-02-24T10:00:00Z"), state.sessions[1].ended)
        assertEquals(0L, state.sessions[1].durationMillis)

        val attributes = sut.metadata("2025-02-24T10:00:01Z")
        assertEquals(0L, attributes[Retention.PreviousSessionSeconds.paramName])
        assertEquals(1950, attributes[Retention.AverageSessionSeconds.paramName])
        assertEquals(3L, attributes[Retention.TotalSessionsCount.paramName])
        assertEquals("2025-02-22", attributes[com.telemetrydeck.sdk.params.Acquisition.FirstSessionDate.paramName])
    }

    @Test
    fun long_gap_between_sessions_is_not_counted() {
        val sut = createSut("2025-02-24T10:00:00Z")
        sut.handleOnForeground(Instant.parse("2025-02-24T10:00:00Z"))
        sut.handleOnBackground(Instant.parse("2025-02-24T10:02:00Z"))
        sut.handleOnForeground(Instant.parse("2025-02-25T10:00:00Z"))

        val attributes = sut.metadata("2025-02-25T10:00:01Z")
        assertEquals(120L, attributes[Retention.PreviousSessionSeconds.paramName])
        assertEquals(120, attributes[Retention.AverageSessionSeconds.paramName])
    }

    @Test
    fun background_time_within_a_session_is_excluded() {
        val sut = createSut("2025-02-24T10:00:00Z")
        sut.handleOnForeground(Instant.parse("2025-02-24T10:00:00Z"))
        sut.handleOnBackground(Instant.parse("2025-02-24T10:01:00Z"))
        sut.handleOnForeground(Instant.parse("2025-02-24T10:03:00Z"))
        sut.handleOnBackground(Instant.parse("2025-02-24T10:04:00Z"))
        sut.handleOnForeground(Instant.parse("2025-02-24T10:08:00Z"))
        sut.handleOnBackground(Instant.parse("2025-02-24T10:09:30Z"))
        sut.handleOnForeground(Instant.parse("2025-02-24T11:00:00Z"))

        val attributes = sut.metadata("2025-02-24T11:00:01Z")
        assertEquals(210L, attributes[Retention.PreviousSessionSeconds.paramName])
        assertEquals(210, attributes[Retention.AverageSessionSeconds.paramName])
    }
}

package com.telemetrydeck.sdk.providers

import android.content.Context
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.telemetrydeck.sdk.HeartbeatFrequency
import com.telemetrydeck.sdk.InMemoryStorage
import com.telemetrydeck.sdk.MemorySignalCache
import com.telemetrydeck.sdk.Signal
import com.telemetrydeck.sdk.TelemetryDeck
import com.telemetrydeck.sdk.TelemetryDeckProvider
import com.telemetrydeck.sdk.TelemetryDeckSignalProcessor
import com.telemetrydeck.sdk.params.Acquisition
import com.telemetrydeck.sdk.params.Retention
import com.telemetrydeck.sdk.params.SDK
import com.telemetrydeck.sdk.signals.Acquisition.NewInstallDetected
import com.telemetrydeck.sdk.signals.Session
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SessionAtLaunchTest {

    private val storage = InMemoryStorage()
    private val clock = TestClock(Instant.parse("2025-02-24T10:00:00Z"))
    private var processIsStarted = false

    private class ForegroundSignalProvider : TelemetryDeckProvider, DefaultLifecycleObserver {
        private var client: TelemetryDeckSignalProcessor? = null

        override fun register(ctx: Context?, client: TelemetryDeckSignalProcessor) {
            this.client = client
            ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        }

        override fun stop() {
            ProcessLifecycleOwner.get().lifecycle.removeObserver(this)
        }

        override fun onStart(owner: LifecycleOwner) {
            client?.processSignal("Provider.foreground")
        }
    }

    private class MarkerProvider : TelemetryDeckProvider {
        override fun register(ctx: Context?, client: TelemetryDeckSignalProcessor) {}
        override fun stop() {}
        override fun enrich(signalType: String, clientUser: String?, additionalPayload: Map<String, Any>): Map<String, Any> =
            additionalPayload + ("Test.marker" to "enriched")
    }

    @Before
    fun setUp() {
        TelemetryDeck.instance = null
    }

    @After
    fun tearDown() {
        TelemetryDeck.stop()
        TelemetryDeck.instance = null
        if (processIsStarted) {
            moveProcessToBackground()
        }
    }

    private fun moveProcessToForeground() {
        val owner = ProcessLifecycleOwner.get()
        owner.javaClass.getMethod("activityStarted\$lifecycle_process").invoke(owner)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        processIsStarted = true
    }

    private fun moveProcessToBackground() {
        val owner = ProcessLifecycleOwner.get()
        owner.javaClass.getMethod("activityStopped\$lifecycle_process").invoke(owner)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        processIsStarted = false
    }

    private fun advanceClock(duration: Duration) {
        clock.now += duration
    }

    private fun start(configure: TelemetryDeck.Builder.() -> Unit = {}): TelemetryDeck = TelemetryDeck.start(
        RuntimeEnvironment.getApplication(),
        TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .storage(storage)
            .signalCache(MemorySignalCache())
            .sessionProvider(SessionTrackingSignalProvider(clock))
            .apply(configure)
    )

    private fun restartProcess(configure: TelemetryDeck.Builder.() -> Unit = {}): TelemetryDeck {
        TelemetryDeck.stop()
        return start(configure)
    }

    private fun storedState(): SessionTrackingSignalProvider.TrackingState =
        Json.decodeFromString(storage.read("telemetrydeckstracking")!!)

    private fun TelemetryDeck.drain(): List<Signal> = cache!!.empty()

    private fun List<Signal>.ofType(type: String): List<Signal> = filter { it.type == type }

    private fun TelemetryDeck.sendProbe(): Signal {
        signal("App.probe")
        return drain().ofType("App.probe").single()
    }

    private fun assertCarriesSession(manager: TelemetryDeck, signal: Signal) {
        Assert.assertNotNull("${signal.type} has no sessionID", signal.sessionID)
        Assert.assertEquals(manager.sessionID.toString(), signal.sessionID)
        Assert.assertTrue(signal.payload.containsKey(Retention.TotalSessionsCount.paramName))
        Assert.assertTrue(signal.payload.containsKey(Retention.DistinctDaysUsed.paramName))
        Assert.assertTrue(signal.payload.containsKey(Acquisition.FirstSessionDate.paramName))
    }

    private fun assertEnrichedLaunchSignal(manager: TelemetryDeck, signal: Signal) {
        assertCarriesSession(manager, signal)
        Assert.assertEquals(JsonPrimitive("enriched"), signal.payload["Test.marker"])
        Assert.assertTrue(signal.payload.containsKey(SDK.Version.paramName))
    }

    @Test
    fun first_heartbeat_held_until_the_first_foreground_carries_the_session() {
        val manager = start()
        TelemetryDeck.startHeartbeatEvents(HeartbeatFrequency.MINUTE)
        Assert.assertTrue(manager.drain().ofType(Session.Heartbeat.signalName).isEmpty())

        moveProcessToForeground()

        val heartbeat = manager.drain().ofType(Session.Heartbeat.signalName).single()
        assertCarriesSession(manager, heartbeat)
    }

    @Test
    fun signal_sent_right_after_start_carries_the_session() {
        val manager = start()

        TelemetryDeck.signal("App.launched")

        val signal = manager.drain().ofType("App.launched").single()
        assertCarriesSession(manager, signal)
    }

    @Test
    fun first_foreground_after_a_cold_start_continues_the_launch_session() {
        val manager = start()
        val launchSessionID = manager.sessionID

        moveProcessToForeground()

        Assert.assertEquals(launchSessionID, manager.sessionID)
        val signals = manager.drain()
        Assert.assertEquals(1, signals.ofType(Session.Started.signalName).size)
        Assert.assertEquals(1, signals.ofType(NewInstallDetected.signalName).size)
        val probe = manager.sendProbe()
        Assert.assertEquals(JsonPrimitive(1), probe.payload[Retention.TotalSessionsCount.paramName])
        Assert.assertEquals(JsonPrimitive(1), probe.payload[Retention.DistinctDaysUsed.paramName])
        Assert.assertEquals(1, storedState().sessions.size)
    }

    @Test
    fun cold_start_within_5_minutes_of_the_last_background_resumes_the_previous_session() {
        val first = start()
        moveProcessToForeground()
        advanceClock(10.minutes)
        moveProcessToBackground()
        val previousSessionID = first.sessionID

        advanceClock(5.minutes)
        val second = restartProcess()
        Assert.assertEquals(previousSessionID, second.sessionID)
        moveProcessToForeground()

        Assert.assertEquals(previousSessionID, second.sessionID)
        Assert.assertTrue(second.drain().ofType(Session.Started.signalName).isEmpty())
        Assert.assertEquals(JsonPrimitive(1), second.sendProbe().payload[Retention.TotalSessionsCount.paramName])
    }

    @Test
    fun cold_start_more_than_5_minutes_after_the_last_background_starts_a_single_new_session() {
        val first = start()
        moveProcessToForeground()
        advanceClock(10.minutes)
        moveProcessToBackground()
        val previousSessionID = first.sessionID

        advanceClock(5.minutes + 1.hours)
        val second = restartProcess()
        val launchSessionID = second.sessionID
        moveProcessToForeground()

        Assert.assertNotEquals(previousSessionID, launchSessionID)
        Assert.assertEquals(launchSessionID, second.sessionID)
        Assert.assertEquals(1, second.drain().ofType(Session.Started.signalName).size)
        val probe = second.sendProbe()
        Assert.assertEquals(JsonPrimitive(2), probe.payload[Retention.TotalSessionsCount.paramName])
        Assert.assertEquals(JsonPrimitive(600), probe.payload[Retention.PreviousSessionSeconds.paramName])
    }

    @Test
    fun returning_to_the_foreground_rotates_the_session_only_after_more_than_5_minutes() {
        val manager = start()
        moveProcessToForeground()
        val firstSessionID = manager.sessionID

        moveProcessToBackground()
        advanceClock(5.minutes)
        moveProcessToForeground()
        Assert.assertEquals(firstSessionID, manager.sessionID)

        moveProcessToBackground()
        advanceClock(5.minutes + 1.hours)
        moveProcessToForeground()

        Assert.assertNotEquals(firstSessionID, manager.sessionID)
        Assert.assertEquals(2, manager.drain().ofType(Session.Started.signalName).size)
    }

    @Test
    fun new_session_is_in_place_before_other_providers_handle_the_foreground() {
        val manager = start { addProvider(ForegroundSignalProvider()) }
        moveProcessToForeground()
        val firstSessionID = manager.sessionID
        Assert.assertEquals(
            firstSessionID.toString(),
            manager.drain().ofType("Provider.foreground").single().sessionID
        )

        moveProcessToBackground()
        advanceClock(10.minutes)
        moveProcessToForeground()

        val foregroundSignal = manager.drain().ofType("Provider.foreground").single()
        Assert.assertNotEquals(firstSessionID, manager.sessionID)
        assertCarriesSession(manager, foregroundSignal)
    }

    @Test
    fun launch_signals_are_enriched_by_all_providers() {
        val manager = start { addProvider(MarkerProvider()) }

        val signals = manager.drain()

        assertEnrichedLaunchSignal(manager, signals.ofType(Session.Started.signalName).single())
        assertEnrichedLaunchSignal(manager, signals.ofType(NewInstallDetected.signalName).single())
    }

    @Test
    fun launch_signals_are_enriched_by_all_providers_when_the_process_is_already_started() {
        moveProcessToForeground()

        val manager = start {
            addProvider(ForegroundSignalProvider())
            addProvider(MarkerProvider())
        }

        val signals = manager.drain()
        assertEnrichedLaunchSignal(manager, signals.ofType(Session.Started.signalName).single())
        assertEnrichedLaunchSignal(manager, signals.ofType(NewInstallDetected.signalName).single())
        assertEnrichedLaunchSignal(manager, signals.ofType("Provider.foreground").single())
    }

    @Test
    fun builder_sessionID_is_the_session_from_start() {
        val sessionID = UUID.randomUUID()
        val manager = start { sessionID(sessionID) }

        Assert.assertEquals(sessionID, manager.sessionID)
        Assert.assertEquals(
            sessionID.toString(),
            manager.drain().ofType(Session.Started.signalName).single().sessionID
        )
        moveProcessToForeground()
        Assert.assertEquals(sessionID, manager.sessionID)
    }

    @Test
    fun builder_sessionID_replaces_a_resumable_session() {
        start()
        moveProcessToForeground()
        moveProcessToBackground()
        advanceClock(1.minutes)

        val sessionID = UUID.randomUUID()
        val manager = restartProcess { sessionID(sessionID) }

        Assert.assertEquals(sessionID, manager.sessionID)
        Assert.assertEquals(1, manager.drain().ofType(Session.Started.signalName).size)
        Assert.assertEquals(2, storedState().sessions.size)
    }

    @Test
    fun newSession_starts_a_session_with_the_given_id() {
        val manager = start()
        manager.drain()
        val sessionID = UUID.randomUUID()

        TelemetryDeck.newSession(sessionID)

        Assert.assertEquals(sessionID, manager.sessionID)
        Assert.assertEquals(
            sessionID.toString(),
            manager.drain().ofType(Session.Started.signalName).single().sessionID
        )
    }

    @Test
    fun background_launch_counts_no_foreground_time_and_continues_on_the_first_foreground() {
        val manager = start()
        val launchSessionID = manager.sessionID

        advanceClock(1.hours)
        moveProcessToForeground()
        advanceClock(1.minutes)
        moveProcessToBackground()

        Assert.assertEquals(launchSessionID, manager.sessionID)
        Assert.assertEquals(60_000L, storedState().sessions.single().durationMillis)
    }

    @Test
    fun background_launch_resuming_a_session_starts_a_new_one_on_a_foreground_more_than_5_minutes_after_the_last_background() {
        val first = start()
        moveProcessToForeground()
        moveProcessToBackground()
        val previousSessionID = first.sessionID

        advanceClock(2.minutes)
        val second = restartProcess()
        Assert.assertEquals(previousSessionID, second.sessionID)
        second.drain()

        advanceClock(1.hours)
        moveProcessToForeground()

        Assert.assertNotEquals(previousSessionID, second.sessionID)
        Assert.assertEquals(1, second.drain().ofType(Session.Started.signalName).size)
        Assert.assertNull(storedState().lastEnteredBackground)
    }

    @Test
    fun background_launch_resuming_a_session_keeps_the_last_background_for_the_next_launch() {
        val first = start()
        moveProcessToForeground()
        moveProcessToBackground()
        val previousSessionID = first.sessionID

        advanceClock(1.minutes)
        restartProcess()
        advanceClock(1.minutes)
        val third = restartProcess()

        Assert.assertEquals(previousSessionID, third.sessionID)
        Assert.assertTrue(third.drain().ofType(Session.Started.signalName).isEmpty())
        Assert.assertEquals(1, storedState().sessions.size)
    }

    @Test
    fun session_tracking_provider_can_be_started_again_after_stop() {
        val provider = SessionTrackingSignalProvider(clock)
        start { sessionProvider(provider) }
        moveProcessToForeground()
        moveProcessToBackground()

        val manager = restartProcess { sessionProvider(provider) }
        val launchSessionID = manager.sessionID
        advanceClock(1.hours)
        moveProcessToForeground()

        Assert.assertNotNull(launchSessionID)
        Assert.assertNotEquals(launchSessionID, manager.sessionID)
    }

    @Test
    fun memory_session_provider_can_be_started_again_after_stop() {
        val provider = MemorySessionProvider()
        val first = start { sessionProvider(provider) }
        val firstSessionID = first.sessionID

        val second = restartProcess { sessionProvider(provider) }

        Assert.assertNotNull(second.sessionID)
        Assert.assertNotEquals(firstSessionID, second.sessionID)
        Assert.assertEquals(1, second.drain().ofType(Session.Started.signalName).size)
    }

    @Test
    fun signal_sent_right_after_start_in_memory_only_mode_carries_the_session() {
        val manager = TelemetryDeck.start(
            RuntimeEnvironment.getApplication(),
            TelemetryDeck.Builder()
                .appID("32CB6574-6732-4238-879F-582FEBEB6536")
                .namespace("test")
                .inMemoryOnly(true)
        )

        TelemetryDeck.signal("App.launched")

        val signal = manager.drain().ofType("App.launched").single()
        Assert.assertNotNull(manager.sessionID)
        Assert.assertEquals(manager.sessionID.toString(), signal.sessionID)
    }
}

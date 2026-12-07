package com.telemetrydeck.sdk.providers

import android.content.Context
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.ProcessLifecycleOwner
import com.telemetrydeck.sdk.DebugLogger
import com.telemetrydeck.sdk.HeartbeatFrequency
import com.telemetrydeck.sdk.MemorySignalCache
import com.telemetrydeck.sdk.TelemetryDeck
import com.telemetrydeck.sdk.TelemetryDeckProvider
import com.telemetrydeck.sdk.TelemetryDeckSignalProcessor
import com.telemetrydeck.sdk.TelemetryManagerConfiguration
import com.telemetrydeck.sdk.signals.Session
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert
import org.junit.Rule
import org.junit.Test
import kotlin.concurrent.thread
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@OptIn(ExperimentalCoroutinesApi::class)
class HeartbeatTrackerProviderTest {

    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val minute = HeartbeatFrequency.MINUTE.intervalMillis
    private val errors = mutableListOf<String>()
    private val recordingLogger = object : DebugLogger {
        override fun error(message: String) {
            errors.add(message)
        }

        override fun debug(message: String) {}
        override fun configure(enabled: Boolean) {}
    }

    private var isActive = true
    private var clockSkew = 0L
    private var onHeartbeat: (() -> Unit)? = null
    private val sendHook = object : TelemetryDeckProvider {
        override fun register(ctx: Context?, client: TelemetryDeckSignalProcessor) {}
        override fun stop() {}
        override fun enrich(signalType: String, clientUser: String?, additionalPayload: Map<String, String>): Map<String, String> {
            if (signalType == Session.Heartbeat.signalName) {
                val hook = onHeartbeat
                onHeartbeat = null
                hook?.invoke()
            }
            return additionalPayload
        }
    }

    private val manager = TelemetryDeck(
        configuration = TelemetryManagerConfiguration("32CB6574-6732-4238-879F-582FEBEB6536", "test"),
        providers = listOf(sendHook)
    ).also {
        it.cache = MemorySignalCache()
        it.logger = recordingLogger
    }

    private var tracker: HeartbeatTrackerProvider? = null

    @After
    fun tearDown() {
        tracker?.stop()
        tracker = null
        TelemetryDeck.instance = null
    }

    private fun TestScope.createTracker(sleep: suspend (Long) -> Unit = { delay(it) }): HeartbeatTrackerProvider {
        val sut = HeartbeatTrackerProvider(
            coroutineContext = backgroundScope.coroutineContext,
            uptime = { testScheduler.currentTime + clockSkew },
            sleep = sleep,
            isAppActive = { isActive },
        )
        sut.register(null, manager)
        tracker = sut
        return sut
    }

    private val heartbeats: Int
        get() = manager.cache?.count() ?: 0

    private fun TestScope.advance(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    private fun TestScope.assertNextHeartbeatAfter(millis: Long) {
        val before = heartbeats
        advance(millis - 1)
        Assert.assertEquals(before, heartbeats)
        advance(1)
        Assert.assertEquals(before + 1, heartbeats)
    }

    private fun TestScope.assertNoHeartbeatFor(millis: Long) {
        val before = heartbeats
        advance(millis)
        Assert.assertEquals(before, heartbeats)
    }

    @Test
    fun firstHeartbeatIsSentImmediatelyAndRepeatsEveryIntervalOfActiveUse() = runTest {
        val sut = createTracker()

        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        Assert.assertTrue(sut.isRunning)
        Assert.assertEquals(1, heartbeats)

        advance(30_000)
        Assert.assertEquals(1, heartbeats)
        advance(30_000)
        Assert.assertEquals(2, heartbeats)
        assertNextHeartbeatAfter(minute)
        assertNextHeartbeatAfter(minute)
        Assert.assertEquals(4, heartbeats)

        val signals = manager.cache?.empty() ?: emptyList()
        Assert.assertTrue(signals.all { it.type == Session.Heartbeat.signalName })
        Assert.assertTrue(signals.all { it.payload.isEmpty() && it.floatValue == null })
        Assert.assertEquals(emptyList<String>(), errors)
    }

    @Test
    fun secondStartHasNoEffect() = runTest {
        val sut = createTracker()

        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        Assert.assertEquals(1, heartbeats)

        advance(minute)
        Assert.assertEquals(2, heartbeats)
    }

    @Test
    fun stopThenStartBeginsAFreshSequence() = runTest {
        val sut = createTracker()
        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        advance(45_000)

        sut.stopHeartbeats()
        Assert.assertFalse(sut.isRunning)
        assertNoHeartbeatFor(10 * minute)
        Assert.assertEquals(1, heartbeats)

        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        Assert.assertTrue(sut.isRunning)
        Assert.assertEquals(2, heartbeats)
        assertNextHeartbeatAfter(minute)
    }

    @Test
    fun nothingIsSentWhileInactiveAndAccumulatedActiveTimeIsKept() = runTest {
        val sut = createTracker()
        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        advance(50_000)

        sut.handleBackground()
        assertNoHeartbeatFor(10 * minute)
        Assert.assertEquals(1, heartbeats)

        sut.handleForeground()
        Assert.assertEquals(1, heartbeats)
        assertNextHeartbeatAfter(10_000)
    }

    @Test
    fun startWhileInactiveSendsNothingUntilActive() = runTest {
        isActive = false
        val sut = createTracker()

        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        Assert.assertTrue(sut.isRunning)
        assertNoHeartbeatFor(10 * minute)
        Assert.assertEquals(0, heartbeats)

        sut.handleForeground()
        Assert.assertEquals(1, heartbeats)
        assertNextHeartbeatAfter(minute)
    }

    @Test
    fun foregroundWhileAlreadyActiveSendsNothing() = runTest {
        val sut = createTracker()
        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        advance(20_000)

        sut.handleForeground()
        Assert.assertEquals(1, heartbeats)
        assertNextHeartbeatAfter(40_000)
    }

    @Test
    fun longGapWhileActiveSendsASingleHeartbeat() = runTest {
        for (gap in listOf(120_000L, 179_500L, 3_600_000L)) {
            manager.cache?.empty()
            clockSkew = 0
            val sut = createTracker()
            sut.startHeartbeats(HeartbeatFrequency.MINUTE)

            clockSkew = gap - minute
            advance(minute)
            Assert.assertEquals("gap $gap", 2, heartbeats)
            assertNextHeartbeatAfter(minute)
            sut.stop()
        }
    }

    @Test
    fun lateTimerWakesCarryExcessActiveTimeTowardTheNextHeartbeat() = runTest {
        val sut = createTracker()
        sut.startHeartbeats(HeartbeatFrequency.MINUTE)

        var nextDelay = minute
        repeat(20) {
            val before = heartbeats
            advance(nextDelay - 1)
            Assert.assertEquals(before, heartbeats)
            clockSkew += 3_750
            advance(1)
            Assert.assertEquals(before + 1, heartbeats)
            nextDelay = 56_250
        }

        Assert.assertEquals(1_203_750L, testScheduler.currentTime + clockSkew)
        Assert.assertEquals(21, heartbeats)
    }

    @Test
    fun excessBelowOneIntervalIsCarriedOverWithoutAnImmediateHeartbeat() = runTest {
        val sut = createTracker()
        sut.startHeartbeats(HeartbeatFrequency.MINUTE)

        clockSkew = 59_500
        advance(minute)
        Assert.assertEquals(2, heartbeats)
        assertNextHeartbeatAfter(500)
        assertNextHeartbeatAfter(minute)
    }

    @Test
    fun backgroundCarriesExcessActiveTimeTowardTheNextHeartbeat() = runTest {
        val sleeps = mutableListOf<Long>()
        val sut = createTracker(sleep = { sleeps.add(it); delay(it) })
        sut.startHeartbeats(HeartbeatFrequency.MINUTE)

        clockSkew += 75_000
        sut.handleBackground()
        Assert.assertEquals(2, heartbeats)

        clockSkew += 600_000
        sut.handleForeground()
        runCurrent()
        Assert.assertEquals(45_000L, sleeps.last())

        clockSkew += 50_000
        sut.handleBackground()
        Assert.assertEquals(3, heartbeats)

        sut.handleForeground()
        assertNextHeartbeatAfter(55_000)
    }

    @Test
    fun backgroundLifecycleEventAfterAFullIntervalSendsTheEarnedHeartbeat() = runTest {
        val sut = createTracker()
        sut.startHeartbeats(HeartbeatFrequency.MINUTE)

        clockSkew += minute
        sut.onStop(ProcessLifecycleOwner.get())
        Assert.assertEquals(2, heartbeats)
        assertNoHeartbeatFor(10 * minute)

        sut.onStart(ProcessLifecycleOwner.get())
        Assert.assertEquals(2, heartbeats)
        assertNextHeartbeatAfter(minute)
    }

    @Test
    fun timerWhoseSleepEndedBeforeBackgroundAndForegroundSendsNothing() = runTest {
        val sleeps = mutableListOf<Pair<Long, Continuation<Unit>>>()
        val sut = createTracker(sleep = { millis -> suspendCoroutine { sleeps.add(millis to it) } })
        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        runCurrent()
        val staleTimer = sleeps.single().second

        clockSkew += 30_000
        sut.handleBackground()
        sut.handleForeground()
        runCurrent()
        Assert.assertEquals(listOf(minute, 30_000L), sleeps.map { it.first })

        clockSkew += 30_000
        staleTimer.resume(Unit)
        runCurrent()
        Assert.assertEquals(2, sleeps.size)
        Assert.assertEquals(1, heartbeats)

        sleeps[1].second.resume(Unit)
        runCurrent()
        Assert.assertEquals(2, heartbeats)
        Assert.assertEquals(minute, sleeps.last().first)
    }

    @Test
    fun backgroundWhileTimerHeartbeatIsBeingSentDoesNotRescheduleTimer() = runTest {
        val sut = createTracker()
        sut.startHeartbeats(HeartbeatFrequency.MINUTE)

        onHeartbeat = { sut.handleBackground() }
        advance(minute)
        Assert.assertEquals(2, heartbeats)
        assertNoHeartbeatFor(10 * minute)

        sut.handleForeground()
        Assert.assertEquals(2, heartbeats)
        assertNextHeartbeatAfter(minute)
    }

    @Test
    fun backgroundWhileFirstHeartbeatIsBeingSentLeavesNoTimer() = runTest {
        val sut = createTracker()
        onHeartbeat = {
            clockSkew += 5_000
            sut.handleBackground()
        }

        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        Assert.assertEquals(1, heartbeats)
        assertNoHeartbeatFor(10 * minute)

        sut.handleForeground()
        Assert.assertEquals(1, heartbeats)
        assertNextHeartbeatAfter(55_000)
    }

    @Test
    fun backgroundAndForegroundWhileFirstHeartbeatFromLifecycleIsBeingSentSendItOnce() = runTest {
        isActive = false
        val sut = createTracker()
        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        onHeartbeat = {
            clockSkew += 5_000
            sut.handleBackground()
            sut.handleForeground()
        }

        sut.handleForeground()
        Assert.assertEquals(1, heartbeats)
        assertNextHeartbeatAfter(55_000)
    }

    @Test
    fun secondStartWhileFirstHeartbeatIsBeingSentHasNoEffect() = runTest {
        val sut = createTracker()
        onHeartbeat = { sut.startHeartbeats(HeartbeatFrequency.MINUTE) }

        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        Assert.assertEquals(1, heartbeats)
        assertNextHeartbeatAfter(minute)
    }

    @Test
    fun stopFromAnotherThreadWaitsForTheHeartbeatBeingSent() = runTest {
        val sut = createTracker()
        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        var stopper: Thread? = null
        var stopReturnedDuringSend = true
        onHeartbeat = {
            stopper = thread { sut.stopHeartbeats() }.also {
                it.join(100)
                stopReturnedDuringSend = !it.isAlive
            }
        }

        advance(minute)
        stopper?.join()
        Assert.assertFalse(stopReturnedDuringSend)
        Assert.assertFalse(sut.isRunning)
        Assert.assertEquals(2, heartbeats)
        assertNoHeartbeatFor(10 * minute)
    }

    @Test
    fun backgroundAndForegroundWhileFirstHeartbeatIsBeingSentSendItOnce() = runTest {
        val sut = createTracker()
        onHeartbeat = {
            clockSkew += 5_000
            sut.handleBackground()
            sut.handleForeground()
        }

        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        Assert.assertEquals(1, heartbeats)
        assertNextHeartbeatAfter(55_000)
    }

    @Test
    fun stopWhileFirstHeartbeatIsBeingSentLeavesTrackerStopped() = runTest {
        val sut = createTracker()
        onHeartbeat = { sut.stopHeartbeats() }

        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        Assert.assertFalse(sut.isRunning)
        Assert.assertEquals(1, heartbeats)

        sut.handleForeground()
        assertNoHeartbeatFor(10 * minute)
        Assert.assertEquals(1, heartbeats)
    }

    @Test
    fun stopAndStartWhileFirstHeartbeatIsBeingSentBeginsOneFreshSequence() = runTest {
        val sut = createTracker()
        onHeartbeat = {
            sut.stopHeartbeats()
            sut.startHeartbeats(HeartbeatFrequency.MINUTE)
            sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        }

        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        Assert.assertTrue(sut.isRunning)
        Assert.assertEquals(2, heartbeats)
        assertNextHeartbeatAfter(minute)
        assertNextHeartbeatAfter(minute)
    }

    @Test
    fun startAfterStopHasNoEffect() = runTest {
        val sut = createTracker()
        sut.stop()

        sut.startHeartbeats(HeartbeatFrequency.MINUTE)
        Assert.assertFalse(sut.isRunning)
        assertNoHeartbeatFor(10 * minute)
        Assert.assertEquals(0, heartbeats)
    }

    @Test
    fun publicApiStartsHeartbeatsAndStoppingTheSdkStopsThem() {
        TelemetryDeck.instance = null
        TelemetryDeck.startHeartbeatEvents(HeartbeatFrequency.MINUTE)
        Assert.assertNull(TelemetryDeck.instance)

        val instance = TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .build(null)
        TelemetryDeck.instance = instance
        val heartbeatTracker = instance.providers.filterIsInstance<HeartbeatTrackerProvider>().single()
        Assert.assertFalse(heartbeatTracker.isRunning)

        TelemetryDeck.startHeartbeatEvents(HeartbeatFrequency.MINUTE)
        Assert.assertTrue(heartbeatTracker.isRunning)

        TelemetryDeck.stopHeartbeatEvents()
        Assert.assertFalse(heartbeatTracker.isRunning)

        TelemetryDeck.startHeartbeatEvents(HeartbeatFrequency.MINUTE)
        TelemetryDeck.stop()
        Assert.assertFalse(heartbeatTracker.isRunning)
        Assert.assertNull(TelemetryDeck.instance)
    }
}

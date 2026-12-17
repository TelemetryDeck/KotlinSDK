package com.telemetrydeck.sdk

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert
import org.junit.Test
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@OptIn(ExperimentalCoroutinesApi::class)
class TelemetryBroadcastTimerTest {

    private fun buildTimer(
        transmitInterval: Long = 10_000L,
        maxBackoffInterval: Long = 300_000L,
    ): TelemetryBroadcastTimer {
        val processor = mockk<TelemetryDeckSignalProcessor>(relaxed = true)
        val logger = mockk<DebugLogger>(relaxed = true)
        return TelemetryBroadcastTimer(
            manager = WeakReference(processor),
            debugLogger = WeakReference(logger),
            transmitInterval = transmitInterval,
            maxBackoffInterval = maxBackoffInterval,
        )
    }

    @Test
    fun backoffGrowsExponentially() {
        val sut = buildTimer(transmitInterval = 10_000L)

        Assert.assertEquals(10_000L, sut.nextInterval(0))
        Assert.assertEquals(20_000L, sut.nextInterval(1))
        Assert.assertEquals(40_000L, sut.nextInterval(2))
        Assert.assertEquals(80_000L, sut.nextInterval(3))
    }

    @Test
    fun backoffCapsAtMax() {
        val sut = buildTimer(transmitInterval = 10_000L, maxBackoffInterval = 300_000L)

        Assert.assertEquals(300_000L, sut.nextInterval(10))
    }

    @Test
    fun successResetsBackoff() {
        val sut = buildTimer(transmitInterval = 10_000L)

        sut.resetBackoff()
        Assert.assertEquals(10_000L, sut.nextInterval())
    }

    @Test
    fun resetBackoffClearsCounter() {
        val sut = buildTimer(transmitInterval = 10_000L)

        sut.resetBackoff()
        Assert.assertEquals(0, sut.currentBackoffFailures())
        Assert.assertEquals(10_000L, sut.nextInterval())
    }

    @Test
    fun clampOnFailureCountAvoidsLongOverflow() {
        val sut = buildTimer(transmitInterval = 10_000L, maxBackoffInterval = 300_000L)

        Assert.assertEquals(300_000L, sut.nextInterval(Int.MAX_VALUE))
    }

    @Test
    fun failedBatchReenqueuesViaAddAll() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val cache = mockk<SignalCache>(relaxed = true)
        val failedSignals = listOf(
            Signal(UUID.randomUUID(), "type1", "user"),
            Signal(UUID.randomUUID(), "type2", "user"),
        )
        every { cache.empty() } returns failedSignals

        val processor = mockk<TelemetryDeckSignalProcessor>(relaxed = true)
        every { processor.signalCache } returns cache
        coEvery { processor.sendAll(any()) } returns Result.failure(Exception("network error"))

        val logger = mockk<DebugLogger>(relaxed = true)
        val timer = TelemetryBroadcastTimer(
            manager = WeakReference(processor),
            debugLogger = WeakReference(logger),
            transmitInterval = 50L,
            coroutineContext = testDispatcher,
        )

        timer.start()
        advanceTimeBy(200L)
        timer.stop()
        advanceUntilIdle()

        verify(atLeast = 1) { cache.addAll(failedSignals) }
        verify(exactly = 0) { cache.add(any()) }
    }

    @Test
    fun failingCacheIsLoggedAndTimerKeepsRunning() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val cache = mockk<SignalCache>(relaxed = true)
        every { cache.empty() } throws IOException("EBADF")

        val processor = mockk<TelemetryDeckSignalProcessor>(relaxed = true)
        every { processor.signalCache } returns cache

        val logger = mockk<DebugLogger>(relaxed = true)
        val timer = TelemetryBroadcastTimer(
            manager = WeakReference(processor),
            debugLogger = WeakReference(logger),
            transmitInterval = 50L,
            coroutineContext = testDispatcher,
        )

        timer.start()
        advanceTimeBy(200L)
        timer.stop()
        advanceUntilIdle()

        verify(atLeast = 2) { cache.empty() }
        verify(atLeast = 2) { logger.error(any()) }
    }

    private fun makeSignals() = (1..3).map { Signal(UUID.randomUUID(), "type$it", "user") }

    private fun inFlightProcessor(
        cache: SignalCache,
        response: CompletableFuture<CancellableContinuation<Result<Unit>>>,
    ): TelemetryDeckSignalProcessor {
        val processor = mockk<TelemetryDeckSignalProcessor>(relaxed = true)
        every { processor.signalCache } returns cache
        coEvery { processor.sendAll(any()) } coAnswers {
            suspendCancellableCoroutine { continuation -> response.complete(continuation) }
        }
        return processor
    }

    private fun inFlightTimer(
        processor: TelemetryDeckSignalProcessor,
        stopTimeout: Long = 2_000L,
        logger: DebugLogger = mockk(relaxed = true),
        coroutineContext: CoroutineContext = SupervisorJob() + Dispatchers.Unconfined,
    ) =
        TelemetryBroadcastTimer(
            manager = WeakReference(processor),
            debugLogger = WeakReference(logger),
            transmitInterval = 1L,
            coroutineContext = coroutineContext,
            stopTimeout = stopTimeout,
        )

    @Test
    fun stopReturnsWithoutWaitingAndAcceptedRequestDoesNotRequeueBatch() {
        val cache = MemorySignalCache()
        cache.addAll(makeSignals())
        val response = CompletableFuture<CancellableContinuation<Result<Unit>>>()
        val processor = inFlightProcessor(cache, response)
        val logger = mockk<DebugLogger>(relaxed = true)
        val timer = inFlightTimer(processor, logger = logger)

        timer.start()
        val continuation = response.get(5, TimeUnit.SECONDS)
        val delivery = timer.stop()
        Assert.assertTrue(delivery.isActive)
        continuation.resume(Result.success(Unit))

        Assert.assertTrue(delivery.isCompleted)
        Assert.assertEquals(0, cache.count())
        coVerify(exactly = 1) { processor.sendAll(any()) }
        verify(exactly = 0) { logger.error(any()) }
    }

    @Test
    fun stopReturnsWithoutWaitingAndFailingRequestRequeuesBatch() {
        val cache = MemorySignalCache()
        val signals = makeSignals()
        cache.addAll(signals)
        val response = CompletableFuture<CancellableContinuation<Result<Unit>>>()
        val timer = inFlightTimer(inFlightProcessor(cache, response))

        timer.start()
        val continuation = response.get(5, TimeUnit.SECONDS)
        val delivery = timer.stop()
        Assert.assertTrue(delivery.isActive)
        continuation.resume(Result.failure(Exception("network error")))

        Assert.assertTrue(delivery.isCompleted)
        Assert.assertEquals(signals, cache.empty())
    }

    @Test
    fun stopWithNothingInFlightCompletesAtOnce() {
        val processor = mockk<TelemetryDeckSignalProcessor>(relaxed = true)
        every { processor.signalCache } returns MemorySignalCache()
        val timer = inFlightTimer(processor)

        timer.start()

        Assert.assertTrue(timer.stop().isCompleted)
    }

    @Test
    fun stopDropsBatchStillInFlightAfterTimeoutAndIgnoresLateResponse() = runTest {
        val cache = MemorySignalCache()
        cache.addAll(makeSignals())
        val response = CompletableFuture<Continuation<Result<Unit>>>()
        val processor = mockk<TelemetryDeckSignalProcessor>(relaxed = true)
        every { processor.signalCache } returns cache
        coEvery { processor.sendAll(any()) } coAnswers {
            suspendCoroutine { continuation -> response.complete(continuation) }
        }
        val timer = inFlightTimer(processor, coroutineContext = StandardTestDispatcher(testScheduler))

        timer.start()
        advanceTimeBy(2L)
        val continuation = response.getNow(null)
        Assert.assertNotNull(continuation)
        val delivery = timer.stop()
        advanceTimeBy(1_999L)
        Assert.assertTrue(delivery.isActive)
        advanceTimeBy(1L)
        runCurrent()
        Assert.assertTrue(delivery.isCompleted)
        Assert.assertEquals(0, cache.count())
        continuation.resume(Result.failure(Exception("network error")))
        advanceUntilIdle()

        Assert.assertEquals(0, cache.count())
        Assert.assertEquals(0, timer.currentBackoffFailures())
    }

    @Test
    fun stopCancelsAndDropsBatchStillInFlightAfterTimeout() = runTest {
        val cache = MemorySignalCache()
        cache.addAll(makeSignals())
        val response = CompletableFuture<CancellableContinuation<Result<Unit>>>()
        val batches = Collections.synchronizedList(mutableListOf<List<Signal>>())
        val processor = mockk<TelemetryDeckSignalProcessor>(relaxed = true)
        every { processor.signalCache } returns cache
        coEvery { processor.sendAll(any()) } coAnswers {
            batches.add(firstArg())
            if (batches.size == 1) {
                suspendCancellableCoroutine { continuation -> response.complete(continuation) }
            } else {
                Result.success(Unit)
            }
        }
        val logger = mockk<DebugLogger>(relaxed = true)
        val timer = inFlightTimer(processor, logger = logger, coroutineContext = StandardTestDispatcher(testScheduler))

        timer.start()
        advanceTimeBy(2L)
        val continuation = response.getNow(null)
        Assert.assertNotNull(continuation)
        val delivery = timer.stop()
        advanceTimeBy(2_000L)
        runCurrent()

        Assert.assertTrue(delivery.isCompleted)
        Assert.assertTrue(continuation.isCancelled)
        Assert.assertEquals(0, cache.count())
        verify(exactly = 1) { logger.error(match { it.contains("dropped 3 signals") }) }

        val later = Signal(UUID.randomUUID(), "later", "user")
        timer.start()
        cache.add(later)
        advanceTimeBy(2L)
        timer.stop()

        Assert.assertEquals(listOf(listOf(later)), batches.drop(1))
        Assert.assertEquals(0, cache.count())
    }

    @Test
    fun restartBeforeStopSettlesKeepsBatchSentAfterTheOneStopWaitedFor() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val cache = MemorySignalCache()
        val signals = makeSignals()
        cache.addAll(signals)
        val response = CompletableFuture<CancellableContinuation<Result<Unit>>>()
        val batches = Collections.synchronizedList(mutableListOf<List<Signal>>())
        val processor = mockk<TelemetryDeckSignalProcessor>(relaxed = true)
        every { processor.signalCache } returns cache
        coEvery { processor.sendAll(any()) } coAnswers {
            batches.add(firstArg())
            if (batches.size == 1) {
                suspendCancellableCoroutine { continuation -> response.complete(continuation) }
            } else {
                Result.success(Unit)
            }
        }
        val logger = mockk<DebugLogger>(relaxed = true)
        val timer = TelemetryBroadcastTimer(
            manager = WeakReference(processor),
            debugLogger = WeakReference(logger),
            transmitInterval = 60_000L,
            coroutineContext = testDispatcher,
        )

        launch(testDispatcher) { timer.flush() }
        runCurrent()
        launch(testDispatcher) { timer.flush() }
        runCurrent()
        val delivery = timer.stop()
        runCurrent()
        timer.start()
        response.getNow(null).resume(Result.failure(Exception("network error")))
        runCurrent()
        timer.stop()
        advanceUntilIdle()

        Assert.assertTrue(delivery.isCompleted)
        Assert.assertEquals(listOf(signals, signals), batches.toList())
        Assert.assertEquals(0, cache.count())
        verify(exactly = 0) { logger.error(match { it.contains("dropped") }) }
    }

    @Test
    fun cancelledFlushCallerLetsRequestCompleteAndDeliversBatchOnce() {
        val cache = MemorySignalCache()
        cache.addAll(makeSignals())
        val response = CompletableFuture<CancellableContinuation<Result<Unit>>>()
        val processor = inFlightProcessor(cache, response)
        val timer = inFlightTimer(processor)

        val caller = CoroutineScope(Dispatchers.Unconfined).launch { timer.flush() }
        val continuation = response.get(5, TimeUnit.SECONDS)
        runBlocking { caller.cancelAndJoin() }

        Assert.assertFalse(continuation.isCancelled)
        continuation.resume(Result.success(Unit))
        runBlocking { timer.flush() }

        Assert.assertEquals(0, cache.count())
        coVerify(exactly = 1) { processor.sendAll(any()) }
    }

    @Test
    fun flushDuringBatchInFlightAlsoSendsSignalsCachedSince() {
        val cache = MemorySignalCache()
        val signals = makeSignals()
        cache.addAll(signals)
        val response = CompletableFuture<CancellableContinuation<Result<Unit>>>()
        val batches = Collections.synchronizedList(mutableListOf<List<Signal>>())
        val processor = mockk<TelemetryDeckSignalProcessor>(relaxed = true)
        every { processor.signalCache } returns cache
        coEvery { processor.sendAll(any()) } coAnswers {
            batches.add(firstArg())
            if (batches.size == 1) {
                suspendCancellableCoroutine { continuation -> response.complete(continuation) }
            } else {
                Result.success(Unit)
            }
        }
        val timer = inFlightTimer(processor)

        val first = CoroutineScope(Dispatchers.Unconfined).launch { timer.flush() }
        val continuation = response.get(5, TimeUnit.SECONDS)
        val later = Signal(UUID.randomUUID(), "later", "user")
        cache.add(later)
        val second = CoroutineScope(Dispatchers.Unconfined).launch { timer.flush() }
        continuation.resume(Result.success(Unit))
        runBlocking {
            first.join()
            second.join()
        }

        Assert.assertEquals(listOf(signals, listOf(later)), batches.toList())
        Assert.assertEquals(0, cache.count())
    }

    @Test
    fun requestFailingWithAnErrorDropsBatchWithoutCountingAFailure() {
        val cache = MemorySignalCache()
        cache.addAll(makeSignals())
        val processor = mockk<TelemetryDeckSignalProcessor>(relaxed = true)
        every { processor.signalCache } returns cache
        coEvery { processor.sendAll(any()) } throws NotImplementedError("broken processor")
        val logger = mockk<DebugLogger>(relaxed = true)
        val timer = TelemetryBroadcastTimer(
            manager = WeakReference(processor),
            debugLogger = WeakReference(logger),
            transmitInterval = 60_000L,
            coroutineContext = SupervisorJob() + Dispatchers.Unconfined,
        )

        runBlocking { timer.flush() }

        Assert.assertEquals(0, cache.count())
        Assert.assertEquals(0, timer.currentBackoffFailures())
        verify(exactly = 1) { logger.error(match { it.contains("dropped 3 signals") }) }
    }

    @Test
    fun requestThrowingAnExceptionRequeuesBatchAndCountsAFailure() {
        val cache = MemorySignalCache()
        val signals = makeSignals()
        cache.addAll(signals)
        val processor = mockk<TelemetryDeckSignalProcessor>(relaxed = true)
        every { processor.signalCache } returns cache
        coEvery { processor.sendAll(any()) } throws IllegalStateException("broken processor")
        val timer = TelemetryBroadcastTimer(
            manager = WeakReference(processor),
            debugLogger = WeakReference(mockk<DebugLogger>(relaxed = true)),
            transmitInterval = 60_000L,
            coroutineContext = SupervisorJob() + Dispatchers.Unconfined,
        )

        runBlocking { timer.flush() }

        Assert.assertEquals(signals, cache.empty())
        Assert.assertEquals(1, timer.currentBackoffFailures())
    }
}

package com.telemetrydeck.sdk

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

internal class TelemetryBroadcastTimer(
    private val manager: WeakReference<TelemetryDeckSignalProcessor>,
    debugLogger: WeakReference<DebugLogger>,
    private val transmitInterval: Long = 10_000L,
    private val maxBackoffInterval: Long = 300_000L,
    coroutineContext: CoroutineContext = SupervisorJob() + Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val stopTimeout: Long = 2_000L,
) {
    private var logger: DebugLogger? = null
    private val consecutiveFailures = AtomicInteger(0)
    private val scope = CoroutineScope(loggingExceptionHandler { logger } + coroutineContext)
    private var job: Job? = null
    @Volatile
    private var pausedUntil: Long? = null
    private val transmissionLock = Any()
    private var transmission: Transmission? = null
    private var isStopped = false

    private class Transmission(val signals: List<Signal>, val cache: SignalCache, val request: Job)

    init {
        this.logger = debugLogger.get()
    }

    internal fun nextInterval(): Long = maxOf(nextInterval(consecutiveFailures.get()), remainingPause())

    internal fun nextInterval(failures: Int): Long {
        if (failures == 0) return transmitInterval
        // Clamp the exponent to 16 to guard against Long overflow; maxBackoffInterval caps the result in practice.
        val factor = 1L shl minOf(failures, 16)
        return minOf(transmitInterval * factor, maxBackoffInterval)
    }

    internal fun resetBackoff() {
        consecutiveFailures.set(0)
    }

    internal fun currentBackoffFailures(): Int = consecutiveFailures.get()

    /**
     * Pauses transmission for [delay] milliseconds, capped at [maxBackoffInterval].
     */
    internal fun pause(delay: Long) {
        pausedUntil = clock() + minOf(delay, maxBackoffInterval)
    }

    /**
     * Milliseconds left until the server-requested pause ends, never more than [maxBackoffInterval].
     */
    internal fun remainingPause(): Long {
        val until = pausedUntil ?: return 0L
        val now = clock()
        if (until - now > maxBackoffInterval) {
            pausedUntil = now + maxBackoffInterval
            return maxBackoffInterval
        }
        return (until - now).coerceAtLeast(0L)
    }

    fun start() {
        synchronized(transmissionLock) {
            isStopped = false
        }
        job?.cancel()
        job = scope.launch {
            while (isActive) {
                delay(nextInterval())
                transmitBatch()
            }
        }
        logger?.debug("Started timer broadcast")
    }

    /**
     * Stops broadcasting giving in flight requests a chance to complete.
     *
     */
    fun stop() {
        val pending = synchronized(transmissionLock) {
            isStopped = true
            transmission
        }
        job?.cancel()
        job = null
        pending?.let { awaitCompletion(it.request) }
        synchronized(transmissionLock) {
            val unsettled = transmission ?: return
            transmission = null
            logger?.error("Batch still in flight after $stopTimeout ms, dropped ${unsettled.signals.count()} signals")
            unsettled.request.cancel()
        }
    }

    private fun awaitCompletion(request: Job) {
        val completed = CountDownLatch(1)
        request.invokeOnCompletion { completed.countDown() }
        try {
            completed.await(stopTimeout, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /**
     * Immediately transmits all cached events without waiting for the next timer tick, resets the backoff counter to 0 before transmitting.
     *
     * Note: Respects the `Retry-After` server header; nothing is transmitted while the server-requested pause is active.
     */
    internal suspend fun flush() {
        consecutiveFailures.set(0)
        if (transmitBatch()) {
            transmitBatch()
        }
    }

    /**
     * Returns [true] if it waited for a batch that was already in flight instead of transmitting the cached events.
     */
    private suspend fun transmitBatch(): Boolean {
        val pause = remainingPause()
        if (pause > 0) {
            logger?.debug("Transmission paused for $pause more ms")
            return false
        }
        return try {
            transmitCachedSignals()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger?.error("Failed to broadcast cached signals: $e ${e.stackTraceToString()}")
            false
        }
    }

    private suspend fun transmitCachedSignals(): Boolean {
        val managerInstance = manager.get() ?: return false
        val cache = managerInstance.signalCache
        if (cache == null) {
            logger?.debug("Signal cache is not available")
            return false
        }
        val (request, joined) = synchronized(transmissionLock) {
            if (isStopped) return false
            transmission?.let { it.request to true } ?: run {
                val signals = cache.empty()
                if (signals.isEmpty()) {
                    logger?.debug("Signal cache is empty, no signals to broadcast")
                    return false
                }
                logger?.debug("Broadcasting ${signals.count()} cached signals")
                scope.launch(start = CoroutineStart.LAZY) { deliver(managerInstance, signals) }.also {
                    transmission = Transmission(signals, cache, it)
                    it.start()
                } to false
            }
        }
        request.join()
        return joined
    }

    private suspend fun deliver(managerInstance: TelemetryDeckSignalProcessor, signals: List<Signal>) {
        var result: Result<Unit>? = null
        try {
            result = managerInstance.sendAll(signals)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger?.error("Failed to broadcast cached signals: $e ${e.stackTraceToString()}")
            result = Result.failure(e)
        } finally {
            settle(signals, result)
        }
    }

    private fun settle(signals: List<Signal>, result: Result<Unit>?) {
        synchronized(transmissionLock) {
            val current = transmission
            if (current == null || current.signals !== signals) return
            transmission = null
            if (result?.isSuccess == true) {
                consecutiveFailures.set(0)
                return
            }
            if (result == null) {
                logger?.error("Outcome of request unknown, dropped ${signals.count()} signals")
                return
            }
            logger?.error("Failed to broadcast cached signals, re-enqueueing ${signals.count()} signals for later")
            consecutiveFailures.incrementAndGet()
            current.cache.addAll(signals)
        }
    }
}

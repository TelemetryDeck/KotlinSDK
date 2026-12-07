package com.telemetrydeck.sdk

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

internal class TelemetryBroadcastTimer(
    private val manager: WeakReference<TelemetryDeckSignalProcessor>,
    debugLogger: WeakReference<DebugLogger>,
    private val transmitInterval: Long = 10_000L,
    private val maxBackoffInterval: Long = 300_000L,
    coroutineContext: CoroutineContext = SupervisorJob() + Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var logger: DebugLogger? = null
    private val consecutiveFailures = AtomicInteger(0)
    private val scope = CoroutineScope(loggingExceptionHandler { logger } + coroutineContext)
    private var job: Job? = null
    @Volatile
    private var pausedUntil: Long? = null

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
        job?.cancel()
        job = scope.launch {
            while (isActive) {
                delay(nextInterval())
                transmitBatch()
            }
        }
        logger?.debug("Started timer broadcast")
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    /**
     * Immediately transmits all cached events without waiting for the next timer tick, resets the backoff counter to 0 before transmitting.
     *
     * Note: Respects the `Retry-After` server header; nothing is transmitted while the server-requested pause is active.
     */
    internal suspend fun flush() {
        consecutiveFailures.set(0)
        transmitBatch()
    }

    private suspend fun transmitBatch() {
        val pause = remainingPause()
        if (pause > 0) {
            logger?.debug("Transmission paused for $pause more ms")
            return
        }
        try {
            transmitCachedSignals()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger?.error("Failed to broadcast cached signals: $e ${e.stackTraceToString()}")
        }
    }

    private suspend fun transmitCachedSignals() {
        val managerInstance = manager.get() ?: return
        val cache = managerInstance.signalCache
        if (cache == null) {
            logger?.debug("Signal cache is not available")
            return
        }
        val signals = cache.empty()
        if (signals.isEmpty()) {
            logger?.debug("Signal cache is empty, no signals to broadcast")
            return
        }
        logger?.debug("Broadcasting ${signals.count()} cached signals")
        val result = try {
            managerInstance.sendAll(signals)
        } catch (e: CancellationException) {
            cache.addAll(signals)
            throw e
        }
        if (result.isFailure) {
            logger?.debug("Failed to broadcast cached signals, re-enqueueing ${signals.count()} signals for later")
            consecutiveFailures.incrementAndGet()
            cache.addAll(signals)
        } else {
            consecutiveFailures.set(0)
        }
    }
}

package com.telemetrydeck.sdk.providers

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.telemetrydeck.sdk.HeartbeatFrequency
import com.telemetrydeck.sdk.TelemetryDeckProvider
import com.telemetrydeck.sdk.TelemetryDeckSignalProcessor
import com.telemetrydeck.sdk.loggingExceptionHandler
import com.telemetrydeck.sdk.runProvider
import com.telemetrydeck.sdk.signals.Session
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import kotlin.coroutines.CoroutineContext

/**
 * Sends a `TelemetryDeck.Session.heartbeat` signal at the beginning of every interval.
 *
 */
internal class HeartbeatTrackerProvider(
    coroutineContext: CoroutineContext = SupervisorJob() + Dispatchers.Default,
    private val uptime: () -> Long = SystemClock::uptimeMillis,
    private val sleep: suspend (Long) -> Unit = ::delay,
    private val isAppActive: () -> Boolean = {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    },
) : TelemetryDeckProvider, DefaultLifecycleObserver {
    @Volatile
    private var manager: WeakReference<TelemetryDeckSignalProcessor>? = null
    private val scope = CoroutineScope(loggingExceptionHandler { manager?.get()?.debugLogger } + coroutineContext)
    private var interval: Long? = null
    private var accumulatedActiveTime = 0L
    private var activeSince: Long? = null
    private var isFirstHeartbeatPending = false
    private var timerJob: Job? = null

    val isRunning: Boolean
        @Synchronized get() = interval != null

    override fun register(ctx: Context?, client: TelemetryDeckSignalProcessor) {
        this.manager = WeakReference(client)
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
    }

    override fun stop() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(this)
        stopHeartbeats()
        this.manager = null
    }

    override fun onStart(owner: LifecycleOwner) {
        runProvider(this, manager?.get()?.debugLogger, Unit) { handleForeground() }
    }

    override fun onStop(owner: LifecycleOwner) {
        runProvider(this, manager?.get()?.debugLogger, Unit) { handleBackground() }
    }

    @Synchronized
    fun startHeartbeats(frequency: HeartbeatFrequency) {
        if (beginHeartbeats(frequency)) {
            sendHeartbeat()
        }
    }

    @Synchronized
    fun stopHeartbeats() {
        timerJob?.cancel()
        timerJob = null
        interval = null
        activeSince = null
        accumulatedActiveTime = 0L
        isFirstHeartbeatPending = false
    }

    @Synchronized
    fun handleForeground() {
        if (becomeActive()) {
            sendHeartbeat()
        }
    }

    @Synchronized
    fun handleBackground() {
        if (becomeInactive()) {
            sendHeartbeat()
        }
    }

    private fun beginHeartbeats(frequency: HeartbeatFrequency): Boolean {
        if (manager == null || interval != null) return false
        interval = frequency.intervalMillis
        accumulatedActiveTime = 0L
        isFirstHeartbeatPending = true
        return isAppActive() && becomeActive()
    }

    private fun becomeActive(): Boolean {
        if (interval == null || activeSince != null) return false
        activeSince = uptime()
        scheduleNextHeartbeat()
        if (!isFirstHeartbeatPending) return false
        isFirstHeartbeatPending = false
        return true
    }

    private fun becomeInactive(): Boolean {
        val interval = this.interval ?: return false
        val since = activeSince ?: return false
        timerJob?.cancel()
        timerJob = null
        activeSince = null
        val totalActiveTime = accumulatedActiveTime + elapsed(since, uptime())
        if (totalActiveTime < interval) {
            accumulatedActiveTime = totalActiveTime
            return false
        }
        accumulatedActiveTime = activeTimeCarriedOver(totalActiveTime, interval)
        return true
    }

    private fun scheduleNextHeartbeat() {
        val interval = this.interval ?: return
        if (activeSince == null || timerJob != null) return
        val delayMillis = (interval - accumulatedActiveTime).coerceAtLeast(0L)
        timerJob = scope.launch {
            sleep(delayMillis)
            handleTimer(coroutineContext.job)
        }
    }

    @Synchronized
    private fun handleTimer(job: Job) {
        if (heartbeatDue(job)) {
            sendHeartbeat()
            scheduleNextHeartbeat()
        }
    }

    private fun heartbeatDue(job: Job): Boolean {
        if (timerJob !== job) return false
        val interval = this.interval ?: return false
        val since = activeSince ?: return false
        timerJob = null
        val now = uptime()
        val totalActiveTime = accumulatedActiveTime + elapsed(since, now)
        activeSince = now
        if (totalActiveTime < interval) {
            accumulatedActiveTime = totalActiveTime
            scheduleNextHeartbeat()
            return false
        }
        accumulatedActiveTime = activeTimeCarriedOver(totalActiveTime, interval)
        return true
    }

    private fun sendHeartbeat() {
        manager?.get()?.processSignal(Session.Heartbeat.signalName)
    }

    private fun activeTimeCarriedOver(totalActiveTime: Long, interval: Long): Long {
        check(interval > 0 && totalActiveTime >= interval)
        val excess = totalActiveTime - interval
        return if (excess < interval) excess else 0L
    }

    private fun elapsed(start: Long, end: Long): Long = (end - start).coerceAtLeast(0L)
}

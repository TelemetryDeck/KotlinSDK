package com.telemetrydeck.sdk.providers

import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.telemetrydeck.sdk.DateSerializer
import com.telemetrydeck.sdk.TelemetryDeckSessionManagerProvider
import com.telemetrydeck.sdk.TelemetryDeckSignalProcessor
import com.telemetrydeck.sdk.TelemetryStorage
import com.telemetrydeck.sdk.UUIDOptionalSerializer
import com.telemetrydeck.sdk.params.Retention
import com.telemetrydeck.sdk.readState
import com.telemetrydeck.sdk.runProvider
import com.telemetrydeck.sdk.signals.Acquisition
import com.telemetrydeck.sdk.signals.Session
import com.telemetrydeck.sdk.writeState
import kotlinx.serialization.Serializable
import java.lang.ref.WeakReference
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
*
* Monitors the app's lifecycle in order to provide Retention and Acquisition parameters.
*
* This provider broadcasts the following additional signals:
* - `TelemetryDeck.Acquisition.newInstallDetected`
* - `TelemetryDeck.Session.started` (when `sendNewSessionBeganSignal` is set to `true`)
*
*/
class SessionTrackingSignalProvider internal constructor(
    private val clock: Clock
) : TelemetryDeckSessionManagerProvider, DefaultLifecycleObserver {
    constructor() : this(Clock.System)

    private var storage: TelemetryStorage? = null
    private var manager: WeakReference<TelemetryDeckSignalProcessor>? = null
    @Volatile
    private var providerState: TrackingState? = null
    private var requestedSessionID: UUID? = null
    private var foregroundSince: Instant? = null
    private val fileName = "telemetrydeckstracking"
    private val utc = TimeZone.getTimeZone("UTC")
    private val dayStringPattern = Regex("""^(\d{4})-(\d{2})-(\d{2})$""")

    /**
     * Restores the persisted state and resumes the previous session if the app left the foreground
     * no more than 5 minutes ago, otherwise starts a new session.
     */
    override fun register(ctx: Context?, client: TelemetryDeckSignalProcessor) {
        this.manager = WeakReference(client)
        this.storage = client.storage
        val launch = startTracking(clock.now())
        if (launch.startedSession) {
            announceSessionStart()
        }
        if (launch.newInstall) {
            this.manager?.get()?.debugLogger?.debug("Session tracking is running for the first time")
            manager?.get()?.processSignal(
                Acquisition.NewInstallDetected.signalName,
                mapOf(
                    com.telemetrydeck.sdk.params.Acquisition.FirstSessionDate.paramName to launch.firstSessionDate
                )
            )
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
    }

    @Synchronized
    private fun startTracking(now: Instant): Launch {
        check(this.providerState == null) { "Session tracking is already running" }
        val restoredState = storage?.readState<TrackingState>(fileName, manager?.get()?.debugLogger)
        val state = repairOldSessions(restoredState ?: TrackingState(emptyList(), emptyList()))
        this.providerState = state

        val requested = requestedSessionID
        requestedSessionID = null
        val runningSessionID = state.sessions.lastOrNull()?.takeIf { it.ended == null }?.id
        val startsSession = if (requested != null) {
            requested != runningSessionID
        } else {
            runningSessionID == null || !resumesAfterBackground(state.lastEnteredBackground, now)
        }
        if (startsSession) {
            this.providerState = state.copy(lastEnteredBackground = null)
            recordSessionStart(requested ?: UUID.randomUUID(), now)
        } else {
            storage?.writeState(fileName, state, manager?.get()?.debugLogger)
        }
        return Launch(startsSession, state.sessions.isEmpty(), dayString(now))
    }

    private data class Launch(val startedSession: Boolean, val newInstall: Boolean, val firstSessionDate: String)

    override fun stop() {
        handleOnStop(clock.now())
        ProcessLifecycleOwner.get().lifecycle.removeObserver(this)
    }

    /**
     * Saves the foreground time of the running session and ends tracking.
     */
    @Synchronized
    internal fun handleOnStop(now: Instant) {
        val currentState = this.providerState
        if (currentState != null && foregroundSince != null) {
            storage?.writeState(fileName, addForegroundTime(currentState, now), manager?.get()?.debugLogger)
        }
        foregroundSince = null
        requestedSessionID = null
        this.providerState = null
    }

    override fun enrich(
        signalType: String,
        clientUser: String?,
        additionalPayload: Map<String, Any>
    ): Map<String, Any> {
        return enrichInternal(signalType, clientUser, additionalPayload, clock.now())
    }

    internal fun enrichInternal(
        signalType: String,
        clientUser: String?,
        additionalPayload: Map<String, Any>,
        now: Instant
    ): Map<String, Any> {
        val signalPayload = additionalPayload.toMutableMap()
        for (item in createMetadata(now)) {
            if (!signalPayload.containsKey(item.key)) {
                signalPayload[item.key] = item.value
            }
        }
        return signalPayload
    }

    private fun createMetadata(now: Instant): Map<String, Any> {
        val currentState = this.providerState?.copy() ?: return emptyMap()

        val thirtyDaysAgo = now - 30.days
        val daysLastMonth = currentState.distinctDays.filter {
            val dayStart = parseDayStart(it) ?: return@filter false
            dayStart > thirtyDaysAgo && dayStart < now
        }

        val attributes = mutableMapOf<String, Any>(
            com.telemetrydeck.sdk.params.Acquisition.FirstSessionDate.paramName to (currentState.distinctDays.firstOrNull() ?: ""),
            Retention.DistinctDaysUsed.paramName to currentState.distinctDays.size,
            Retention.DistinctDaysUsedLastMonth.paramName to daysLastMonth.size,
            Retention.TotalSessionsCount.paramName to (currentState.lifetimeSessionsCount ?: 0),
        )

        if (currentState.sessions.isNotEmpty()) {
            val completedSessions = currentState.sessions.filter { it.ended != null }
            if (completedSessions.isNotEmpty()) {
                attributes[Retention.AverageSessionSeconds.paramName] =
                    completedSessions.map { it.durationMillis / 1000 }.average().toInt()

                val lastCompletedSession = completedSessions.lastOrNull {it.ended != null }
                if (lastCompletedSession != null) {
                    attributes[Retention.PreviousSessionSeconds.paramName] = lastCompletedSession.durationMillis / 1000
                }
            }
        }

        return attributes
    }

    override fun onStart(owner: LifecycleOwner) {
        runProvider(this, manager?.get()?.debugLogger, Unit) { handleOnForeground() }
    }

    /**
     * Continues the current session, or starts a new one when the app has spent more than 5 minutes in the background.
     */
    fun handleOnForeground(now: Instant = clock.now()) {
        if (enterForeground(now)) {
            announceSessionStart()
        }
    }

    @Synchronized
    private fun enterForeground(now: Instant): Boolean {
        this.manager?.get()?.debugLogger?.debug("Session tracking entering the foreground")
        val currentState = this.providerState
            ?: throw IllegalStateException("Session tracking is not running yet")
        val lastEnteredBackground = currentState.lastEnteredBackground
        val startsSession = lastEnteredBackground != null && !resumesAfterBackground(lastEnteredBackground, now)
        if (lastEnteredBackground != null) {
            val foregroundState = currentState.copy(lastEnteredBackground = null)
            this.providerState = foregroundState
            if (startsSession) {
                recordSessionStart(UUID.randomUUID(), now)
            } else {
                storage?.writeState(fileName, foregroundState, manager?.get()?.debugLogger)
            }
        }
        if (foregroundSince == null) {
            foregroundSince = now
        }
        return startsSession
    }

    /**
     * Returns `true` if no more than 5 minutes have expired since the app was sent in the background
     * */
    private fun resumesAfterBackground(lastEnteredBackground: Instant?, now: Instant): Boolean {
        if (lastEnteredBackground == null) {
            return false
        }
        return now - lastEnteredBackground <= 5.minutes
    }

    private fun startNewSessionAndTruncateStorage(state: TrackingState, now: Instant, sessionID: UUID): TrackingState {
        val newSession = StoredSession(sessionID, now, null, 0)
        var result = state.copy()
        val lifetimeSessionsCount = (result.lifetimeSessionsCount ?: 0) + 1
        result = result.copy(
            sessions = result.sessions + newSession,
            lifetimeSessionsCount = lifetimeSessionsCount,
            distinctDays = (result.distinctDays + dayString(now)).distinctBy { it.lowercase() }
        )

        // truncate started more than 90 days ago
        val cutOff = now - 90.days
        val survivingSessions = result.sessions.filter { it.firstStart > cutOff }

        result = result.copy(
            sessions = survivingSessions
        )

        return result
    }

    private fun endLastSessionIfPresent(state: TrackingState, now: Instant): TrackingState {
        val lastSession = state.sessions.lastOrNull()
        if (lastSession == null || lastSession.ended != null) {
            return state
        }

        this.manager?.get()?.debugLogger?.debug("Session tracking finalizing current session")
        return state.copy(
            sessions = state.sessions.dropLast(1) + lastSession.copy(ended = now),
        )
    }

    /**
     * Adds the time spent in the foreground since [foregroundSince] to the running session.
     */
    private fun addForegroundTime(state: TrackingState, now: Instant): TrackingState {
        val since = foregroundSince ?: return state
        val lastSession = state.sessions.lastOrNull()
        if (lastSession == null || lastSession.ended != null) {
            return state
        }
        val foregroundMillis = (now - since).inWholeMilliseconds.coerceAtLeast(0)
        return state.copy(
            sessions = state.sessions.dropLast(1) + lastSession.copy(durationMillis = lastSession.durationMillis + foregroundMillis),
        )
    }

    private fun dayString(instant: Instant): String {
        val calendar = GregorianCalendar(utc)
        calendar.timeInMillis = instant.toEpochMilliseconds()
        val year = calendar.get(Calendar.YEAR).toString().padStart(4, '0')
        val month = (calendar.get(Calendar.MONTH) + 1).toString().padStart(2, '0')
        val day = calendar.get(Calendar.DAY_OF_MONTH).toString().padStart(2, '0')
        return "$year-$month-$day"
    }

    private fun parseDayStart(value: String): Instant? {
        val match = dayStringPattern.matchEntire(value) ?: return null
        val (year, month, day) = match.destructured
        return try {
            val calendar = GregorianCalendar(utc)
            calendar.clear()
            calendar.set(year.toInt(), month.toInt() - 1, day.toInt())
            Instant.fromEpochMilliseconds(calendar.timeInMillis)
        } catch (e: Exception) {
            null
        }
    }

    private fun repairOldSessions(state: TrackingState): TrackingState {
        // repair missing sessionID if session was started without one
        return state.copy(
            sessions = state.sessions.map {
                if (it.ended == null && it.id == null) {
                    it.copy(id = UUID.randomUUID())
                } else {
                    it
                }
            }
        )
    }

    override fun onStop(owner: LifecycleOwner) {
        runProvider(this, manager?.get()?.debugLogger, Unit) { handleOnBackground() }
    }

    @Synchronized
    fun handleOnBackground(now: Instant = clock.now()) {
        this.manager?.get()?.debugLogger?.debug("Session tracking is shutting down")
        val currentState = this.providerState?.let {
            addForegroundTime(it, now).copy(lastEnteredBackground = now)
        }
        foregroundSince = null
        if (currentState != null) {
            this.providerState = currentState
            storage?.writeState(fileName, currentState, manager?.get()?.debugLogger)
        } else {
            this.manager?.get()?.debugLogger?.debug("Session tracking state is empty")
        }
    }

    @Serializable
    data class StoredSession(
        // Identifier of the session
        @Serializable(with = UUIDOptionalSerializer::class)
        val id: UUID? = null,
        @Serializable(with = DateSerializer::class)
        val firstStart: Instant,
        @Serializable(with = DateSerializer::class)
        val ended: Instant?,
        // The time the app spent in the foreground during the session, updated whenever the app enters the background
        val durationMillis: Long
    )

    @Serializable
    data class TrackingState(
        val sessions: List<StoredSession>,
        // A list of dates on which we have seen the user
        val distinctDays: List<String>,
        val lifetimeSessionsCount: Long? = null,
        @Serializable(with = DateSerializer::class)
        val lastEnteredBackground: Instant? = null
    )

    @Synchronized
    override fun getCurrentSessionID(): UUID? {
        return this.providerState?.sessions?.firstOrNull {it.ended == null}?.id
    }

    override fun startNewSession(sessionID: UUID) {
        synchronized(this) {
            recordSessionStart(sessionID, clock.now())
        }
        announceSessionStart()
    }

    private fun recordSessionStart(sessionID: UUID, now: Instant) {
        this.manager?.get()?.debugLogger?.debug("Starting a new session $sessionID")
        var currentState = this.providerState?.copy()
            ?: throw IllegalStateException("Session tracking is not running yet")
        currentState = addForegroundTime(currentState, now)
        if (foregroundSince != null) {
            foregroundSince = now
        }
        currentState = endLastSessionIfPresent(currentState, now)
        currentState = startNewSessionAndTruncateStorage(currentState, now, sessionID)
        storage?.writeState(fileName, currentState, manager?.get()?.debugLogger)
        this.providerState = currentState
    }

    private fun announceSessionStart() {
        if (manager?.get()?.configuration?.sendNewSessionBeganSignal == true) {
            manager?.get()?.processSignal(
                Session.Started.signalName
            )
        }
    }

    /**
     * Requests the initial sessionID
     *
     * - Will be used as the sessionID if a new session is started.
     * - If a session is being resumed from state the requested sessionID is not the same as the current sessionID, a new session wil be started with the requested id
     */
    @Synchronized
    override fun setFirstSessionID(sessionID: UUID) {
        if (this.providerState != null) {
            throw IllegalStateException("Session tracking is already running")
        }
        requestedSessionID = sessionID
    }
}
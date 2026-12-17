package com.telemetrydeck.sdk.providers

import com.telemetrydeck.sdk.TelemetryDeck
import com.telemetrydeck.sdk.signals.Acquisition
import com.telemetrydeck.sdk.signals.Session
import org.junit.After
import org.junit.Assert
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MemorySessionProviderTest {

    private var sessionProvider: MemorySessionProvider? = null

    @After
    fun tearDown() {
        sessionProvider = null
        TelemetryDeck.instance = null
    }

    @Test
    fun sessionStarted_emitted_when_configured() {
        val context = RuntimeEnvironment.getApplication()
        val manager = TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .inMemoryOnly(true)
            .sendNewSessionBeganSignal(true)
            .build(context)

        sessionProvider = manager.sessionManager as? MemorySessionProvider
        Assert.assertNotNull(sessionProvider)

        val signals = manager.cache?.empty() ?: emptyList()
        val sessionStartedSignals = signals.filter { it.type == Session.Started.signalName }

        Assert.assertEquals(1, sessionStartedSignals.size)
    }

    @Test
    fun sessionStarted_not_emitted_when_disabled() {
        val context = RuntimeEnvironment.getApplication()
        val manager = TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .inMemoryOnly(true)
            .sendNewSessionBeganSignal(false)
            .build(context)

        sessionProvider = manager.sessionManager as? MemorySessionProvider
        Assert.assertNotNull(sessionProvider)

        val signals = manager.cache?.empty() ?: emptyList()
        val sessionStartedSignals = signals.filter { it.type == Session.Started.signalName }

        Assert.assertEquals(0, sessionStartedSignals.size)
    }

    @Test
    fun newInstallDetected_never_emitted() {
        val context = RuntimeEnvironment.getApplication()
        val manager = TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .inMemoryOnly(true)
            .sendNewSessionBeganSignal(true)
            .build(context)

        sessionProvider = manager.sessionManager as? MemorySessionProvider
        Assert.assertNotNull(sessionProvider)

        val signals = manager.cache?.empty() ?: emptyList()
        val newInstallSignals = signals.filter { it.type == Acquisition.NewInstallDetected.signalName }

        Assert.assertEquals(0, newInstallSignals.size)
    }

    @Test
    fun signal_sent_after_build_carries_the_session() {
        val context = RuntimeEnvironment.getApplication()
        val manager = TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .inMemoryOnly(true)
            .build(context)

        sessionProvider = manager.sessionManager as? MemorySessionProvider
        Assert.assertNotNull(sessionProvider)
        val sessionID = sessionProvider!!.getCurrentSessionID()
        manager.signal("App.launched")

        Assert.assertNotNull(sessionID)
        Assert.assertEquals(sessionID.toString(), manager.cache?.empty()?.single { it.type == "App.launched" }?.sessionID)
    }

    @Test
    fun setFirstSessionID_is_honored() {
        val context = RuntimeEnvironment.getApplication()
        val sessionID = UUID.randomUUID()
        val manager = TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .inMemoryOnly(true)
            .sessionID(sessionID)
            .build(context)

        sessionProvider = manager.sessionManager as? MemorySessionProvider
        Assert.assertNotNull(sessionProvider)

        Assert.assertEquals(sessionID, sessionProvider!!.getCurrentSessionID())
    }

    @Test
    fun startNewSession_emits_sessionStarted() {
        val context = RuntimeEnvironment.getApplication()
        val manager = TelemetryDeck.Builder()
            .appID("32CB6574-6732-4238-879F-582FEBEB6536")
            .namespace("test")
            .inMemoryOnly(true)
            .sendNewSessionBeganSignal(true)
            .build(context)

        sessionProvider = manager.sessionManager as? MemorySessionProvider
        Assert.assertNotNull(sessionProvider)

        val newSessionID = UUID.randomUUID()
        sessionProvider!!.startNewSession(newSessionID)

        val signals = manager.cache?.empty() ?: emptyList()
        val sessionStartedSignals = signals.filter { it.type == Session.Started.signalName }

        Assert.assertEquals(2, sessionStartedSignals.size)
        Assert.assertEquals(newSessionID, sessionProvider!!.getCurrentSessionID())
    }
}

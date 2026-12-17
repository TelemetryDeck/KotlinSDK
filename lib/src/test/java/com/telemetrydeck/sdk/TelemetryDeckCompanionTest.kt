package com.telemetrydeck.sdk

import android.content.Context
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.net.URL
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class TelemetryDeckCompanionTest {

    @Before
    fun setUp() {
        TelemetryDeck.instance = null
    }

    @After
    fun tearDown() {
        TelemetryDeck.instance = null
    }

    @Test
    fun companion_signal_before_init_does_not_throw() {
        Assert.assertNull(TelemetryDeck.instance)
        TelemetryDeck.signal("foo")
    }

    private val idleClientFactory = object : TelemetryApiClientFactory {
        override fun create(apiBaseURL: URL, showDebugLogs: Boolean, namespace: String, logger: DebugLogger?) =
            object : TelemetryApiClient {
                override suspend fun send(signals: List<Signal>) {}
                override fun getServiceUrl(): URL = apiBaseURL
            }
    }

    private fun builder() = TelemetryDeck.Builder()
        .appID(UUID.randomUUID())
        .namespace("test")
        .apiClientFactory(idleClientFactory)

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stop_then_start_restores_every_unsent_signal() {
        val context = RuntimeEnvironment.getApplication()
        val cacheFile = File(context.cacheDir, "telemetrydeck.json")
        cacheFile.delete()
        val pendingSaves = StandardTestDispatcher()
        val stoppedCache = PersistentSignalCache(context.cacheDir, null, ioDispatcher = pendingSaves)

        TelemetryDeck.start(context, builder().signalCache(stoppedCache))
        TelemetryDeck.signal("first")
        TelemetryDeck.signal("second")
        TelemetryDeck.signal("third")
        TelemetryDeck.stop()

        val restarted = TelemetryDeck.start(context, builder())
        val restored = restarted.cache?.empty()?.map { it.type }.orEmpty()
        restarted.cache?.addAll(listOf(Signal(UUID.randomUUID(), "restarted", "user")))
        TelemetryDeck.stop()
        pendingSaves.scheduler.advanceUntilIdle()

        Assert.assertTrue("restored $restored", restored.containsAll(listOf("first", "second", "third")))
        val onDisk = Json.decodeFromString<List<Signal>>(cacheFile.readText()).map { it.type }
        Assert.assertTrue("on disk $onDisk", "restarted" in onDisk && "first" !in onDisk)
    }

    @Test
    fun stop_releases_the_instance_before_shutting_it_down() {
        val context = RuntimeEnvironment.getApplication()
        var instanceDuringStop: TelemetryDeck? = null
        val provider = object : TelemetryDeckProvider {
            override fun register(ctx: Context?, client: TelemetryDeckSignalProcessor) {}
            override fun stop() {
                instanceDuringStop = TelemetryDeck.getInstance()
            }
        }

        val started = TelemetryDeck.start(context, builder().inMemoryOnly(true).addProvider(provider))
        TelemetryDeck.stop()

        Assert.assertNotNull(started)
        Assert.assertNull(instanceDuringStop)
        Assert.assertNull(TelemetryDeck.getInstance())
    }
}

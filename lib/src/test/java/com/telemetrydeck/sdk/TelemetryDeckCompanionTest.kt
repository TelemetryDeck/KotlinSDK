package com.telemetrydeck.sdk

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class TelemetryDeckCompanionTest {
    @get:Rule
    val folder = TemporaryFolder()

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

        val restartedCache = PersistentSignalCache(context.cacheDir, null, ioDispatcher = StandardTestDispatcher(pendingSaves.scheduler))
        val restarted = TelemetryDeck.start(context, builder().signalCache(restartedCache))
        pendingSaves.scheduler.advanceUntilIdle()
        val restored = restarted.cache?.empty()?.map { it.type }.orEmpty()
        restarted.cache?.addAll(listOf(Signal(UUID.randomUUID(), "restarted", "user")))
        TelemetryDeck.stop()
        pendingSaves.scheduler.advanceUntilIdle()

        Assert.assertTrue("restored $restored", restored.containsAll(listOf("first", "second", "third")))
        val onDisk = Json.decodeFromString<List<Signal>>(cacheFile.readText()).map { it.type }
        Assert.assertTrue("on disk $onDisk", "restarted" in onDisk && "first" !in onDisk)
    }

    private fun startWithBatchInFlight(io: TestDispatcher, response: CompletableDeferred<Unit>, requests: AtomicInteger): TelemetryDeck {
        val pendingClientFactory = object : TelemetryApiClientFactory {
            override fun create(apiBaseURL: URL, showDebugLogs: Boolean, namespace: String, logger: DebugLogger?) =
                object : TelemetryApiClient {
                    override suspend fun send(signals: List<Signal>) {
                        requests.incrementAndGet()
                        response.await()
                    }
                    override fun getServiceUrl(): URL = apiBaseURL
                }
        }
        val manager = TelemetryDeck.start(
            RuntimeEnvironment.getApplication(),
            builder()
                .apiClientFactory(pendingClientFactory)
                .signalCache(PersistentSignalCache(folder.root, null, ioDispatcher = io)),
        )
        manager.broadcastTimer?.stop()
        manager.broadcastTimer = TelemetryBroadcastTimer(
            manager = WeakReference(manager),
            debugLogger = WeakReference(manager.logger),
            transmitInterval = 60_000L,
            coroutineContext = StandardTestDispatcher(io.scheduler),
        )
        repeat(3) { TelemetryDeck.signal("inFlight") }
        CoroutineScope(io).launch { manager.flush() }
        io.scheduler.runCurrent()
        repeat(5_000) { TelemetryDeck.signal("accepted") }
        return manager
    }

    private fun typesOnDisk() = Json.decodeFromString<List<Signal>>(File(folder.root, "telemetrydeck.json").readText()).map { it.type }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stop_returns_while_a_batch_is_in_flight_and_the_cache_is_unwritten_then_keeps_both() {
        val io = StandardTestDispatcher()
        val response = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        startWithBatchInFlight(io, response, requests)

        TelemetryDeck.stop()

        Assert.assertEquals(1, requests.get())
        Assert.assertFalse("accepted" in typesOnDisk())
        response.completeExceptionally(IOException("offline"))
        io.scheduler.advanceUntilIdle()

        Assert.assertEquals(3, typesOnDisk().count { it == "inFlight" })
        Assert.assertEquals(5_000, typesOnDisk().count { it == "accepted" })
        Assert.assertEquals(1, requests.get())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun shutdown_ends_at_the_stop_timeout_when_the_batch_in_flight_is_never_answered() {
        val io = StandardTestDispatcher()
        val requests = AtomicInteger()
        startWithBatchInFlight(io, CompletableDeferred(), requests)
        val stoppedAt = io.scheduler.currentTime

        TelemetryDeck.stop()
        io.scheduler.advanceUntilIdle()

        Assert.assertEquals(2_000L, io.scheduler.currentTime - stoppedAt)
        Assert.assertEquals(0, typesOnDisk().count { it == "inFlight" })
        Assert.assertEquals(5_000, typesOnDisk().count { it == "accepted" })
        Assert.assertEquals(1, requests.get())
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
